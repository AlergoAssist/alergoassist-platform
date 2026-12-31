import test from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./verify-qa-ecs-tasks.mjs', import.meta.url))
const root = fileURLToPath(new URL('../../', import.meta.url))
const digest = 'sha256:' + 'a'.repeat(64)
const envoyImage = 'registry/alergoassist/envoy@sha256:' + 'e'.repeat(64)

function fixture(service) {
  const image = `registry/alergoassist/${service}-service@${digest}`
  const revision = `arn:qa:task-definition/${service}:2`
  const arns = [`arn:qa:task/${service}-1`, `arn:qa:task/${service}-2`]
  const definitions = service === 'consultation'
    ? [
        { name: service, image },
        { name: 'prepare-envoy', image },
        { name: 'prepare-scratch', image },
        { name: 'envoy', image: envoyImage },
      ]
    : [service, 'prepare-scratch'].map((name) => ({ name, image }))
  const tasks = arns.map((taskArn) => ({
    taskArn,
    taskDefinitionArn: revision,
    lastStatus: 'RUNNING',
    healthStatus: 'HEALTHY',
    containers: service === 'consultation'
      ? [
          { name: service, lastStatus: 'RUNNING', imageDigest: digest },
          { name: 'prepare-envoy', lastStatus: 'STOPPED', exitCode: 0, imageDigest: digest },
          { name: 'prepare-scratch', lastStatus: 'STOPPED', exitCode: 0, imageDigest: digest },
          { name: 'envoy', lastStatus: 'RUNNING', imageDigest: 'sha256:' + 'e'.repeat(64) },
        ]
      : [
          { name: service, lastStatus: 'RUNNING', imageDigest: digest },
          { name: 'prepare-scratch', lastStatus: 'STOPPED', exitCode: 0, imageDigest: digest },
        ],
  }))
  return { service, image, revision, arns, definitions, response: { tasks, failures: [] } }
}

function runValidator({ service, image, revision, arns, definitions, response }) {
  return spawnSync(process.execPath, [script, service, revision, image, JSON.stringify(definitions), ...arns], {
    input: JSON.stringify(response),
    encoding: 'utf8',
    env: { ...process.env, CONSULTATION_ENVOY_IMAGE: envoyImage },
  })
}

test('accepts all healthy replicas of the expected revision and digest in any response order', () => {
  const data = fixture('identity')
  data.response.tasks.reverse()
  const result = runValidator(data)
  assert.equal(result.status, 0, result.stderr)
})

test('rejects an incomplete response, duplicate task, or ECS failure', () => {
  for (const change of [
    ({ tasks }) => tasks.pop(),
    ({ tasks }) => { tasks[1] = tasks[0] },
    ({ failures }) => failures.push({ reason: 'MISSING' }),
  ]) {
    const data = fixture('patient')
    change(data.response)
    const result = runValidator(data)
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /did not describe all requested tasks/)
  }
})

test('rejects a replica with a stale revision, a non-running task, or unhealthy status', () => {
  for (const [field, value] of Object.entries({
    taskDefinitionArn: 'arn:qa:task-definition/identity:1',
    lastStatus: 'PENDING',
    healthStatus: 'UNHEALTHY',
  })) {
    const data = fixture('identity')
    data.response.tasks[1][field] = value
    const result = runValidator(data)
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /not healthy and running on the expected revision/)
  }
})

test('rejects a missing container, an incorrect runtime digest, or a stopped application', () => {
  for (const change of [
    (containers) => containers.pop(),
    (containers) => { containers[0].imageDigest = 'sha256:' + 'b'.repeat(64) },
    (containers) => { containers[1].imageDigest = 'sha256:' + 'b'.repeat(64) },
    (containers) => { containers[0].lastStatus = 'STOPPED' },
  ]) {
    const data = fixture('identity')
    change(data.response.tasks[1].containers)
    const result = runValidator(data)
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /expected containers and image digest/)
  }
})

test('rejects an incorrect ECR registry or immutable digest', () => {
  const data = fixture('appointment')
  for (const image of [
    data.image.replace('registry', 'other-registry'),
    data.image.replace(digest, 'sha256:' + 'b'.repeat(64)),
  ]) {
    const result = runValidator({ ...data, image })
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /expected immutable image/)
  }
})

test('rejects a scratch initializer that has not stopped successfully', () => {
  for (const state of [
    { lastStatus: 'RUNNING', exitCode: 0 },
    { lastStatus: 'STOPPED', exitCode: 1 },
    { lastStatus: 'STOPPED' },
  ]) {
    const data = fixture('patient')
    data.response.tasks[1].containers[1] = { name: 'prepare-scratch', imageDigest: digest, ...state }
    const result = runValidator(data)
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /scratch initializer did not stop with exit code 0/)
  }
})

test('passes every replica ARN as a separate argument for all supported services', () => {
  const services = [fixture('identity'), fixture('patient'), fixture('appointment'), fixture('consultation'), fixture('notification')]
  const responses = services.flatMap(({ service, revision, arns, definitions, response }) => [
    `    describe-services+${service}) printf '%s\\n' $'ACTIVE\\t2\\t2\\t0\\t${revision}' ;;`,
    `    describe-task-definition+${revision}) printf '%s\\n' '${JSON.stringify(definitions)}' ;;`,
    `    list-tasks+${service}) printf '%s\\t%s\\n' '${arns[0]}' '${arns[1]}' ;;`,
    `    describe-tasks+${arns[0]}) [[ "$#" == 4 && "$2" == '${arns[1]}' && "$3" == --output && "$4" == json ]] || return 22`,
    `      printf '%s\\n' '${JSON.stringify(response)}' ;;`,
  ])
  const bashMock = [
    'aws() {',
    '  local operation="$2"',
    '  shift 2',
    '  if [[ "$1" == --cluster ]]; then shift 2; fi',
    '  shift',
    '  case "$operation+$1" in',
    ...responses,
    '    *) return 23 ;;',
    '  esac',
    '}',
    'QA_CLUSTER_NAME=qa-test-cluster',
    'source scripts/ci/verify-qa-ecs.sh "$@"',
  ].join('\n')

  const result = spawnSync(process.env.QA_TEST_BASH || 'bash', ['-s', '--', ...services.map(({ service, image }) => service + '=' + image)], {
    cwd: root,
    input: bashMock + '\n',
    encoding: 'utf8',
    env: { ...process.env, CONSULTATION_ENVOY_IMAGE: envoyImage },
  })
  assert.ifError(result.error)
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stdout, /identity: ACTIVE, 2\/2 healthy tasks/)
  assert.match(result.stdout, /patient: ACTIVE, 2\/2 healthy tasks/)
  assert.match(result.stdout, /appointment: ACTIVE, 2\/2 healthy tasks/)
  assert.match(result.stdout, /consultation: ACTIVE, 2\/2 healthy tasks/)
  assert.match(result.stdout, /notification: ACTIVE, 2\/2 healthy tasks/)
})
