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
}
const taskAddress = 'module.environment.aws_ecs_task_definition.app["identity"]'
const serviceAddress = 'module.environment.aws_ecs_service.app["identity"]'

function taskDefinition(image) {
  return JSON.stringify([
    { name: 'prepare-scratch', image, essential: false, environment: [], secrets: [] },
    { name: 'identity', image, essential: true, environment: [{ name: 'SERVER_ADDRESS', value: '0.0.0.0' }], secrets: [] },
  ])
}

function runValidator(plan, services = ['identity']) {
  const directory = mkdtempSync(join(tmpdir(), 'qa-plan-test-'))
  const planPath = join(directory, 'plan.json')
  const imagesPath = join(directory, 'images.json')
  const servicesPath = join(directory, 'services.json')
  try {
    writeFileSync(planPath, JSON.stringify(plan))
    writeFileSync(imagesPath, JSON.stringify(imageMap))
    writeFileSync(servicesPath, JSON.stringify(services))
    return spawnSync(process.execPath, [script, planPath, imagesPath, servicesPath], { encoding: 'utf8' })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
}

function validPlan() {
  const image = `${'763348635102'}.dkr.ecr.us-east-1.amazonaws.com/${imageMap.identity.repository}@${imageMap.identity.digest}`
  return {
    resource_changes: [
      {
        address: taskAddress,
        type: 'aws_ecs_task_definition',
        mode: 'managed',
        change: {
          actions: ['delete', 'create'],
          before: { family: 'alergoassist-qa-identity', revision: 1, container_definitions: taskDefinition('old') },
          after: { family: 'alergoassist-qa-identity', revision: 2, container_definitions: taskDefinition(image) },
        },
      },
      {
        address: serviceAddress,
        type: 'aws_ecs_service',
        mode: 'managed',
        change: {
          actions: ['update'],
          before: { name: 'identity', desired_count: 1, task_definition: 'old' },
          after: { name: 'identity', desired_count: 1, task_definition: 'new' },
        },
      },
    ],
  }
}

test('accepts an image-only task definition and a known new service revision', () => {
  const result = runValidator(validPlan())
  assert.equal(result.status, 0, result.stderr)
  const summary = JSON.parse(result.stdout)
  assert.equal(summary.length, 2)
  assert.equal(summary[0].service, 'identity')
})

test('accepts a preflight with no selected services and no managed changes', () => {
  const result = runValidator({ resource_changes: [] }, [])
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

test('rejects a non-ECS infrastructure change', () => {
  const plan = validPlan()
  plan.resource_changes.push({ address: 'aws_db_instance.patient', type: 'aws_db_instance', mode: 'managed', change: { actions: ['update'] } })
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Unexpected Terraform resource change/)
})

test('rejects a service update that changes desired capacity', () => {
  const plan = validPlan()
  plan.resource_changes[1].change.after.desired_count = 2
  const result = runValidator(plan)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ECS service settings changed beyond task definition/)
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
  assert.match(result.stderr, /Unexpected Terraform resource change/)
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

test('rejects unknown task definition settings outside computed metadata', () => {
  const plan = validPlan()
  plan.resource_changes[0].change.after_unknown = { memory: true, arn: true }
  const result = runValidator(plan)

  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /unknown non-image settings/)
})
