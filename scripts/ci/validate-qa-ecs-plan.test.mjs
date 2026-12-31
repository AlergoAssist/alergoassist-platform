import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./validate-qa-ecs-plan.mjs', import.meta.url))
const imageMap = {
  identity: { repository: 'alergoassist/identity-service', digest: `sha256:${'a'.repeat(64)}` },
  patient: { repository: 'alergoassist/patient-service', digest: `sha256:${'b'.repeat(64)}` },
  appointment: { repository: 'alergoassist/appointment-service', digest: `sha256:${'c'.repeat(64)}` },
  consultation: { repository: 'alergoassist/consultation-service', digest: `sha256:${'d'.repeat(64)}` },
  notification: { repository: 'alergoassist/notification-service', digest: `sha256:${'e'.repeat(64)}` },
}
const envoyImage = `763348635102.dkr.ecr.us-east-1.amazonaws.com/alergoassist/envoy@sha256:${'e'.repeat(64)}`
const taskAddress = 'module.environment.aws_ecs_task_definition.app["identity"]'
const serviceAddress = 'module.environment.aws_ecs_service.app["identity"]'

function taskDefinition(image, service) {
  const containers = [
    { name: 'prepare-scratch', image, essential: false, environment: [], secrets: [] },
  ]
  if (service === 'consultation') {
    containers.push(
      { name: 'prepare-envoy', image, essential: false, environment: [], secrets: [] },
      { name: 'envoy', image: envoyImage, essential: true, environment: [], secrets: [] },
    )
  }
  containers.push({ name: service, image, essential: true, environment: [{ name: 'SERVER_ADDRESS', value: '0.0.0.0' }], secrets: [] })
  return JSON.stringify(containers)
}

function runValidator(plan, services = ['identity'], mode = 'automatic') {
  const directory = mkdtempSync(join(tmpdir(), 'qa-plan-test-'))
  const planPath = join(directory, 'plan.json')
  const imagesPath = join(directory, 'images.json')
  const servicesPath = join(directory, 'services.json')
  try {
    writeFileSync(planPath, JSON.stringify(plan))
    writeFileSync(imagesPath, JSON.stringify(imageMap))
    writeFileSync(servicesPath, JSON.stringify(services))
    return spawnSync(process.execPath, [script, planPath, imagesPath, servicesPath, mode], {
      encoding: 'utf8',
      env: { ...process.env, SHARED_AWS_ACCOUNT_ID: '763348635102', CONSULTATION_ENVOY_IMAGE: envoyImage },
    })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
}

function validPlan(service = 'identity') {
  const { repository, digest } = imageMap[service]
  const image = `763348635102.dkr.ecr.us-east-1.amazonaws.com/${repository}@${digest}`
  const family = `alergoassist-qa-${service}`
  return {
    resource_changes: [
      {
        address: taskAddress.replace('identity', service),
        type: 'aws_ecs_task_definition',
        mode: 'managed',
        change: {
          actions: ['delete', 'create'],
          before: { family, revision: 1, container_definitions: taskDefinition('old', service) },
          after: { family, revision: 2, container_definitions: taskDefinition(image, service) },
        },
      },
      {
        address: serviceAddress.replace('identity', service),
        type: 'aws_ecs_service',
        mode: 'managed',
        change: {
          actions: ['update'],
          before: { name: service, desired_count: 1, task_definition: 'old' },
          after: { name: service, desired_count: 1, task_definition: 'new' },
        },
      },
    ],
  }
}

for (const service of ['identity', 'patient', 'appointment', 'consultation', 'notification']) {
  test(`accepts an image-only task definition and a known new service revision for ${service}`, () => {
    const result = runValidator(validPlan(service), [service])
    assert.equal(result.status, 0, result.stderr)
    const summary = JSON.parse(result.stdout)
    assert.deepEqual(summary.map(({ service }) => service), [service, service])
  })
}

test('accepts Notification only as a future opt-in image-only ECS change', () => {
  const result = runValidator(validPlan('notification'), ['notification'])
  assert.equal(result.status, 0, result.stderr)
})

test('rejects a Notification change when its immutable digest is absent', () => {
  const result = runValidator(validPlan('notification'), ['notification'], 'automatic')
  const directory = mkdtempSync(join(tmpdir(), 'qa-plan-missing-notification-'))
  try {
    const planPath = join(directory, 'plan.json')
    const imagesPath = join(directory, 'images.json')
    const servicesPath = join(directory, 'services.json')
    writeFileSync(planPath, JSON.stringify(validPlan('notification')))
    writeFileSync(imagesPath, JSON.stringify({ identity: imageMap.identity, patient: imageMap.patient }))
    writeFileSync(servicesPath, JSON.stringify(['notification']))
    const missing = spawnSync(process.execPath, [script, planPath, imagesPath, servicesPath], {
      encoding: 'utf8',
      env: { ...process.env, SHARED_AWS_ACCOUNT_ID: '763348635102', CONSULTATION_ENVOY_IMAGE: envoyImage },
    })
    assert.notEqual(missing.status, 0)
    assert.match(missing.stderr, /image map must contain|Missing or invalid immutable image digest/)
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
  assert.equal(result.status, 0, result.stderr)
})

test('accepts the computed metadata and empty tags_all mask from an AWS provider replacement plan', () => {
  const plan = validPlan()
  const { change } = plan.resource_changes[0]
  const arnWithoutRevision = 'arn:aws:ecs:us-east-1:000000000000:task-definition/alergoassist-qa-identity'
  Object.assign(change.before, {
    arn: `${arnWithoutRevision}:1`,
    arn_without_revision: arnWithoutRevision,
    id: change.before.family,
    tags_all: { Environment: 'qa' },
  })
  delete change.after.revision
  change.after.tags_all = { Environment: 'qa' }
  change.after_unknown = { arn: true, arn_without_revision: true, id: true, revision: true, tags_all: {} }

  const result = runValidator(plan)
  assert.equal(result.status, 0, result.stderr)
})

test('accepts ECS addresses owned by the nested app-cluster module', () => {
  const plan = validPlan()
  plan.resource_changes[0].address = plan.resource_changes[0].address.replace('module.environment.', 'module.environment.module.app_cluster.')
  plan.resource_changes[1].address = plan.resource_changes[1].address.replace('module.environment.', 'module.environment.module.app_cluster.')
  const result = runValidator(plan)
  assert.equal(result.status, 0, result.stderr)
})

test('accepts a preflight with no selected services and no managed changes', () => {
  const result = runValidator({ resource_changes: [] }, [])
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(JSON.parse(result.stdout), [])
})

test('ignores no-op and read-only resources in an otherwise strict preflight', () => {
  const result = runValidator({
    resource_changes: [
      { address: 'aws_db_instance.patient', type: 'aws_db_instance', mode: 'managed', change: { actions: ['no-op'] } },
      { address: 'data.aws_caller_identity.current', type: 'aws_caller_identity', mode: 'data', change: { actions: ['read'] } },
    ],
  }, [])
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(JSON.parse(result.stdout), [])
})

test('rejects ECS or infrastructure changes in a preflight with no selected services', () => {
  const infrastructurePlan = {
    resource_changes: [
      { address: 'aws_db_instance.patient', mode: 'managed', change: { actions: ['update'] } },
    ],
  }

  for (const plan of [validPlan(), infrastructurePlan]) {
    const result = runValidator(plan, [])
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /requires a no-op Terraform plan/)
  }
})

test('accepts an unknown service revision when Terraform marks task_definition after_unknown', () => {
  const plan = validPlan()
  plan.resource_changes[1].change.after.task_definition = null
  plan.resource_changes[1].change.after_unknown = { task_definition: true }
  const result = runValidator(plan)

  assert.equal(result.status, 0, result.stderr)
})

test('rejects an ECS service whose task definition reference does not change', () => {
  const plan = validPlan()
  plan.resource_changes[1].change.after.task_definition = plan.resource_changes[1].change.before.task_definition
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /does not advance to a new revision/)
})

test('rejects a changed runtime environment in a task definition', () => {
  const plan = validPlan()
  const after = JSON.parse(plan.resource_changes[0].change.after.container_definitions)
  after[1].environment[0].value = 'changed'
  plan.resource_changes[0].change.after.container_definitions = JSON.stringify(after)
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Container settings changed beyond image references/)
})

test('rejects a changed secret reference without printing it', () => {
  const plan = validPlan('patient')
  const { change } = plan.resource_changes[0]
  const after = JSON.parse(change.after.container_definitions)
  const secretReference = 'synthetic-secret-reference'
  after[1].secrets = [{ name: 'TOKEN', valueFrom: secretReference }]
  change.after.container_definitions = JSON.stringify(after)

  const result = runValidator(plan, ['patient'])
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Container settings changed beyond image references/)
  assert.ok(!result.stderr.includes(secretReference))
})

test('rejects malformed container definitions without printing their contents', () => {
  const plan = validPlan()
  const privateMarker = 'synthetic-private-value'
  plan.resource_changes[0].change.after.container_definitions = `[{${privateMarker}}]`
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Cannot validate container definitions/)
  assert.ok(!result.stderr.includes(privateMarker))
})

test('rejects an infrastructure update in the automatic validator', () => {
  const plan = validPlan()
  plan.resource_changes.push({ address: 'aws_db_instance.patient', type: 'aws_db_instance', mode: 'managed', change: { actions: ['update'] } })
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected or unsafe infrastructure change/)
})

test('manual mode accepts only an approved ASG capacity update', () => {
  const plan = validPlan()
  plan.resource_changes.push({
    address: 'module.environment.module.app_cluster.aws_autoscaling_group.this[0]',
    type: 'aws_autoscaling_group',
    mode: 'managed',
    change: { actions: ['update'], before: { desired_capacity: 0 }, after: { desired_capacity: 2 } },
  })
  const result = runValidator(plan, ['identity'], 'manual')
  assert.equal(result.status, 0, result.stderr)
  assert.ok(JSON.parse(result.stdout).some((change) => change.address.endsWith('aws_autoscaling_group.this[0]')))
})

test('manual mode rejects persistent changes even when they are non-destructive', () => {
  const plan = validPlan()
  plan.resource_changes.push({ address: 'aws_db_instance.patient', type: 'aws_db_instance', mode: 'managed', change: { actions: ['update'] } })
  const result = runValidator(plan, ['identity'], 'manual')
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Persistent infrastructure change is not allowed/)
})

test('manual mode accepts only a zero-to-one ECS capacity transition', () => {
  const plan = { resource_changes: [{
    address: 'module.environment.module.app_cluster.aws_ecs_service.app["identity"]',
    type: 'aws_ecs_service',
    mode: 'managed',
    change: {
      actions: ['update'],
      before: { name: 'identity', desired_count: 0, task_definition: 'same' },
      after: { name: 'identity', desired_count: 1, task_definition: 'same' },
    },
  }] }
  const result = runValidator(plan, ['identity'], 'manual')
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(JSON.parse(result.stdout)[0].capacity_transition, [0, 1])
})

test('manual inactive mode rejects removal of non-zero ASG capacity', () => {
  const plan = validPlan()
  plan.resource_changes.push({
    address: 'module.environment.module.app_cluster.aws_autoscaling_group.this[0]',
    type: 'aws_autoscaling_group',
    mode: 'managed',
    change: { actions: ['delete'], before: { min_size: 1, desired_capacity: 1 }, after: null },
  })
  const result = runValidator(plan, ['identity'], 'manual-inactive')
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /non-zero capacity/)
})

test('manual inactive mode accepts deletion only for an approved transient resource', () => {
  const plan = validPlan()
  plan.resource_changes.push({
    address: 'module.environment.module.app_cluster.aws_autoscaling_group.this[0]',
    type: 'aws_autoscaling_group',
    mode: 'managed',
    change: { actions: ['delete'], before: { min_size: 0, desired_capacity: 0 }, after: null },
  })
  const result = runValidator(plan, ['identity'], 'manual-inactive')
  assert.equal(result.status, 0, result.stderr)
})

test('manual inactive mode accepts only runtime-owned discovery records and ALB resources', () => {
  const plan = {
    resource_changes: [
      {
        address: 'module.environment.aws_route53_record.discovery["appointment"]',
        type: 'aws_route53_record',
        mode: 'managed',
        change: { actions: ['delete'], before: { name: 'appointment.qa.alergoassist.internal' }, after: null },
      },
      {
        address: 'module.environment.module.load_balancer.aws_security_group.alb[0]',
        type: 'aws_security_group',
        mode: 'managed',
        change: { actions: ['delete'], before: { name: 'alergoassist-qa-alb' }, after: null },
      },
    ],
  }
  const result = runValidator(plan, [], 'manual-inactive')
  assert.equal(result.status, 0, result.stderr)
})

test('active to active is an idempotent no-op', () => {
  const result = runValidator({ resource_changes: [] }, [], 'manual')
  assert.equal(result.status, 0, result.stderr)
})

test('active to inactive accepts the bounded runtime transition contract', () => {
  const result = runValidator({ resource_changes: [
    {
      address: 'module.platform.terraform_data.contract',
      type: 'terraform_data', mode: 'managed',
      change: { actions: ['update'], before: { input: 'active' }, after: { input: 'inactive' } },
    },
    {
      address: 'module.environment.module.app_cluster.aws_autoscaling_group.this[0]',
      type: 'aws_autoscaling_group', mode: 'managed',
      change: { actions: ['update'], before: { min_size: 2, desired_capacity: 2 }, after: { min_size: 0, desired_capacity: 0 } },
    },
    {
      address: 'module.environment.aws_route53_record.discovery["appointment"]',
      type: 'aws_route53_record', mode: 'managed',
      change: { actions: ['delete'], before: { name: 'appointment.qa.alergoassist.internal' }, after: null },
    },
  ] }, [], 'manual-inactive')
  assert.equal(result.status, 0, result.stderr)
})

test('inactive to active accepts recovery of runtime capacity and discovery', () => {
  const result = runValidator({ resource_changes: [
    {
      address: 'module.environment.module.app_cluster.aws_autoscaling_group.this[0]',
      type: 'aws_autoscaling_group', mode: 'managed',
      change: { actions: ['update'], before: { min_size: 0, desired_capacity: 0 }, after: { min_size: 2, desired_capacity: 2 } },
    },
    {
      address: 'module.environment.aws_route53_record.discovery["identity"]',
      type: 'aws_route53_record', mode: 'managed',
      change: { actions: ['create'], before: null, after: { name: 'identity.qa.alergoassist.internal' } },
    },
  ] }, [], 'manual')
  assert.equal(result.status, 0, result.stderr)
})

test('inactive to inactive is an idempotent no-op', () => {
  const result = runValidator({ resource_changes: [] }, [], 'manual-inactive')
  assert.equal(result.status, 0, result.stderr)
})

test('manual inactive mode rejects a persistent Route 53 zone', () => {
  const result = runValidator({
    resource_changes: [{
      address: 'module.environment.aws_route53_zone.discovery[0]',
      type: 'aws_route53_zone',
      mode: 'managed',
      change: { actions: ['delete'], before: { name: 'qa.alergoassist.internal' }, after: null },
    }],
  }, [], 'manual-inactive')
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Persistent infrastructure change is not allowed|protected or unapproved/)
})

test('rejects a service update that changes desired capacity', () => {
  const plan = validPlan()
  plan.resource_changes[1].change.after.desired_count = 2
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ECS service settings changed beyond task definition/)
})

test('rejects an unknown ECS service setting and names it', () => {
  const plan = validPlan()
  plan.resource_changes[1].change.after_unknown = { task_definition: true, network_configuration: [{ subnets: true }] }
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /unknown settings beyond its task definition for identity: network_configuration\./)
})

test('rejects a task definition replacement when the image did not change', () => {
  const plan = validPlan()
  plan.resource_changes[0].change.before.container_definitions =
    plan.resource_changes[0].change.after.container_definitions
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /does not change an image/)
})

test('rejects task definition creation without a prior revision', () => {
  const plan = validPlan()
  plan.resource_changes[0].change.actions = ['create']
  plan.resource_changes[0].change.before = null
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected or unsafe task definition change/)
})

test('requires the corresponding ECS service update for a task definition replacement', () => {
  const plan = validPlan()
  plan.resource_changes.pop()
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /must be paired/)
})

test('rejects infrastructure deletion', () => {
  const plan = validPlan()
  plan.resource_changes.push({
    address: 'aws_security_group_rule.unexpected',
    type: 'aws_security_group_rule',
    mode: 'managed',
    change: { actions: ['delete'], before: {}, after: null },
  })
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected or unsafe infrastructure change/)
})

test('rejects infrastructure replacement', () => {
  const plan = validPlan()
  plan.resource_changes.push({
    address: 'aws_security_group_rule.replaced',
    type: 'aws_security_group_rule',
    mode: 'managed',
    change: { actions: ['delete', 'create'], before: {}, after: {} },
  })
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected or unsafe infrastructure change/)
})

test('rejects changes to a service that was not selected', () => {
  const plan = validPlan()
  const patientAddress = serviceAddress.replace('identity', 'patient')
  plan.resource_changes.push({
    address: patientAddress,
    type: 'aws_ecs_service',
    mode: 'managed',
    change: { actions: ['update'], before: {}, after: {} },
  })
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected or unsafe ECS service change/)
})

test('rejects a task definition whose planned image digest differs from the approved digest', () => {
  const plan = validPlan()
  const after = JSON.parse(plan.resource_changes[0].change.after.container_definitions)
  after[1].image = after[1].image.replace(imageMap.identity.digest, `sha256:${'c'.repeat(64)}`)
  plan.resource_changes[0].change.after.container_definitions = JSON.stringify(after)
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /does not match its published digest/)
})

test('rejects sensitive task definition changes', () => {
  const plan = validPlan()
  plan.resource_changes[0].change.after_sensitive = { container_definitions: true }
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Sensitive resource changes are not allowed/)
})

test('reports only the names of unknown CPU and memory settings', () => {
  const plan = validPlan()
  const { change } = plan.resource_changes[0]
  const plannedValue = 'synthetic-value-not-for-diagnostics'
  change.after.memory = plannedValue
  change.before_unknown = { cpu: true }
  change.after_unknown = { memory: true, arn: true, arn_without_revision: true }
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /unknown non-image settings for identity: cpu, memory\./)
  assert.ok(!result.stderr.includes(plannedValue))
})

test('rejects unknown tags and attributes absent from the provider schema', () => {
  const plan = validPlan()
  plan.resource_changes[0].change.after_unknown = { tags_all: { Environment: true }, arn_prefix: true }
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /unknown non-image settings for identity: arn_prefix, tags_all\./)
})

test('rejects changes to known tags_all values', () => {
  const plan = validPlan()
  const { change } = plan.resource_changes[0]
  change.before.tags_all = { Environment: 'qa' }
  change.after.tags_all = { Environment: 'changed' }
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Task definition settings changed beyond container images/)
})
