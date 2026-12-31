import { readFileSync, writeFileSync } from 'node:fs'

const [sourcePath, destinationPath, service, repository, digest, registryAccount, workloadContractPath] = process.argv.slice(2)
if (!sourcePath || !destinationPath || !service || !repository || !digest || !registryAccount) {
  throw new Error('Usage: ecs-task-definition-input.mjs <source.json> <destination.json> <service> <repository> <digest> <registry-account> [workload-contract.json]')
}
if (!/^[a-z0-9]+(?:[._/-][a-z0-9]+)*$/.test(repository)) throw new Error('Invalid ECR repository.')
if (!/^sha256:[a-f0-9]{64}$/.test(digest)) throw new Error('Invalid immutable image digest.')
if (!/^\d{12}$/.test(registryAccount)) throw new Error('Invalid ECR registry account.')

const source = JSON.parse(readFileSync(sourcePath, 'utf8'))
const workloadInput = workloadContractPath ? JSON.parse(readFileSync(workloadContractPath, 'utf8')) : null
if (workloadInput !== null && (typeof workloadInput !== 'object' || Array.isArray(workloadInput))) {
  throw new Error('Workload contract must be an object.')
}
const isLegacyEnvironment = workloadInput !== null && !('env' in workloadInput) && !('secret_fields' in workloadInput) && !('secret_refs' in workloadInput)
const workload = workloadInput === null ? null : (isLegacyEnvironment ? { env: workloadInput } : workloadInput)
if (workload?.env !== undefined && (typeof workload.env !== 'object' || Array.isArray(workload.env) ||
  Object.values(workload.env).some((value) => typeof value !== 'string'))) {
  throw new Error('Workload environment must be an object containing only string values.')
}
const secretArnPattern = /^arn:aws:secretsmanager:[^:]+:\d{12}:secret:[^:]+$/
const secretRefPattern = /^arn:aws:secretsmanager:[^:]+:\d{12}:secret:[^:]+(?::[^:]+)?::$/
const buildSecrets = (contract) => {
  if (!('secret_fields' in contract) && !('secret_refs' in contract)) return null
  const fields = contract.secret_fields ?? {}
  const refs = contract.secret_refs ?? {}
  if ([fields, refs].some((value) => typeof value !== 'object' || Array.isArray(value) ||
    Object.values(value).some((entry) => typeof entry !== 'string'))) {
    throw new Error('Workload secret fields and references must be string maps.')
  }
  const names = [...Object.keys(fields), ...Object.keys(refs)]
  if (new Set(names).size !== names.length) throw new Error('Workload secret names must not be duplicated.')
  if (Object.keys(fields).length > 0 && (typeof contract.secret_arn !== 'string' || !secretArnPattern.test(contract.secret_arn))) {
    throw new Error('Workload secret fields require a valid Secrets Manager ARN.')
  }
  if (Object.values(refs).some((value) => !secretRefPattern.test(value))) {
    throw new Error('Workload secret references must be Secrets Manager ARNs.')
  }
  return [
    ...Object.entries(fields).map(([name, field]) => ({ name, valueFrom: `${contract.secret_arn}:${field}::` })),
    ...Object.entries(refs).map(([name, valueFrom]) => ({ name, valueFrom })),
  ]
}
const workloadSecrets = workload === null ? null : buildSecrets(workload)
const definition = source.taskDefinition ?? source
const allowedFields = [
  'family', 'taskRoleArn', 'executionRoleArn', 'networkMode', 'containerDefinitions', 'volumes',
  'placementConstraints', 'requiresCompatibilities', 'cpu', 'memory', 'pidMode', 'ipcMode',
  'proxyConfiguration', 'inferenceAccelerators', 'ephemeralStorage', 'runtimePlatform', 'tags',
  'enableFaultInjection',
]
const result = Object.fromEntries(allowedFields
  .filter((field) => definition[field] !== undefined)
  .map((field) => [field, definition[field]]))
if (!Array.isArray(result.containerDefinitions) || result.containerDefinitions.length === 0) {
  throw new Error('The source task definition has no containers.')
}

const expectedImage = `${registryAccount}.dkr.ecr.us-east-1.amazonaws.com/${repository}@${digest}`
let serviceContainers = 0
result.containerDefinitions = result.containerDefinitions.map((container) => {
  if (container.name === 'envoy') return container
  if (container.name === service || container.name === 'prepare-scratch' || container.name === 'prepare-envoy') {
    serviceContainers += 1
    if (container.name !== service || workload === null) return { ...container, image: expectedImage }
    const updated = {
      ...container,
      image: expectedImage,
      ...(workload.env === undefined ? {} : {
        environment: Object.entries(workload.env).map(([name, value]) => ({ name, value })),
      }),
      ...(workloadSecrets === null ? {} : { secrets: workloadSecrets }),
    }
    if (Array.isArray(workload.entrypoint)) updated.entryPoint = workload.entrypoint
    if (Array.isArray(workload.command)) updated.command = workload.command
    if (typeof workload.healthcheck === 'string') {
      updated.healthCheck = { ...(container.healthCheck ?? {}), command: ['CMD-SHELL', workload.healthcheck] }
    }
    return updated
  }
  return container
})
if (serviceContainers === 0) throw new Error(`No deployable containers found for ${service}.`)

writeFileSync(destinationPath, `${JSON.stringify(result)}\n`, { mode: 0o600 })
