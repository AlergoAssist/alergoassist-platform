import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./ecs-task-definition-input.mjs', import.meta.url))

function run(source, service = 'identity', repository = `alergoassist/${service}-service`, digest = `sha256:${'a'.repeat(64)}`, workloadEnv = undefined) {
  const directory = mkdtempSync(join(tmpdir(), 'ecs-task-definition-test-'))
  const input = join(directory, 'source.json')
  const output = join(directory, 'output.json')
  const workloadEnvPath = workloadEnv === undefined ? undefined : join(directory, 'workload-env.json')
  try {
    writeFileSync(input, JSON.stringify(source))
    if (workloadEnvPath) writeFileSync(workloadEnvPath, JSON.stringify(workloadEnv))
    const args = [script, input, output, service, repository, digest, '763348635102']
    if (workloadEnvPath) args.push(workloadEnvPath)
    const result = spawnSync(process.execPath, args, { encoding: 'utf8' })
    return { result, output: result.status === 0 ? JSON.parse(readFileSync(output, 'utf8')) : null }
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
}

test('rebuilds only application containers with the approved immutable digest', () => {
  const { result, output } = run({ taskDefinition: {
    family: 'alergoassist-qa-identity',
    revision: 8,
    taskDefinitionArn: 'arn:ignored',
    containerDefinitions: [
      { name: 'prepare-scratch', image: 'old' },
      { name: 'identity', image: 'old' },
      { name: 'envoy', image: 'envoyproxy/envoy:v1.31.0' },
    ],
  } })
  assert.equal(result.status, 0, result.stderr)
  assert.equal(output.family, 'alergoassist-qa-identity')
  assert.equal(output.revision, undefined)
  assert.equal(output.taskDefinitionArn, undefined)
  assert.equal(output.containerDefinitions[0].image, `763348635102.dkr.ecr.us-east-1.amazonaws.com/alergoassist/identity-service@sha256:${'a'.repeat(64)}`)
  assert.equal(output.containerDefinitions[1].image, output.containerDefinitions[0].image)
  assert.equal(output.containerDefinitions[2].image, 'envoyproxy/envoy:v1.31.0')
})

test('rejects malformed digests and missing application containers', () => {
  const malformed = run({ containerDefinitions: [{ name: 'identity', image: 'old' }] }, 'identity', undefined, 'latest')
  assert.notEqual(malformed.result.status, 0)
  const missing = run({ containerDefinitions: [{ name: 'sidecar', image: 'old' }] })
  assert.notEqual(missing.result.status, 0)
})

test('applies the non-sensitive Terraform workload environment only to the application container', () => {
  const { result, output } = run({ containerDefinitions: [
    { name: 'identity', image: 'old', environment: [{ name: 'STALE', value: 'yes' }], secrets: [{ name: 'JWT_PRIVATE_PEM', valueFrom: 'arn:secret:jwt' }] },
    { name: 'envoy', image: 'envoyproxy/envoy:v1.31.0', environment: [{ name: 'SIDECAR', value: 'keep' }] },
  ] }, 'identity', undefined, undefined, {
    IDENTITY_ALLOWED_ORIGINS: 'http://academic.example.test',
    IDENTITY_ALLOW_ACADEMIC_HTTP_ORIGIN: 'true',
  })
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(output.containerDefinitions[0].environment, [
    { name: 'IDENTITY_ALLOWED_ORIGINS', value: 'http://academic.example.test' },
    { name: 'IDENTITY_ALLOW_ACADEMIC_HTTP_ORIGIN', value: 'true' },
  ])
  assert.deepEqual(output.containerDefinitions[0].secrets, [{ name: 'JWT_PRIVATE_PEM', valueFrom: 'arn:secret:jwt' }])
  assert.deepEqual(output.containerDefinitions[1].environment, [{ name: 'SIDECAR', value: 'keep' }])
})
