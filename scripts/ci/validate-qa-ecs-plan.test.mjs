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

function runValidator(plan) {
  const directory = mkdtempSync(join(tmpdir(), 'qa-plan-test-'))
  const planPath = join(directory, 'plan.json')
  const imagesPath = join(directory, 'images.json')
  const servicesPath = join(directory, 'services.json')
  try {
    writeFileSync(planPath, JSON.stringify(plan))
    writeFileSync(imagesPath, JSON.stringify(imageMap))
    writeFileSync(servicesPath, JSON.stringify(['identity']))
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

test('accepts an image-only task definition and service update', () => {
  const result = runValidator(validPlan())
  assert.equal(result.status, 0, result.stderr)
  const summary = JSON.parse(result.stdout)
  assert.equal(summary.length, 2)
  assert.equal(summary[0].service, 'identity')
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
