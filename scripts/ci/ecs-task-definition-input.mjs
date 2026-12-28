import { readFileSync, writeFileSync } from 'node:fs'

const [sourcePath, destinationPath, service, repository, digest, registryAccount, workloadEnvPath] = process.argv.slice(2)
if (!sourcePath || !destinationPath || !service || !repository || !digest || !registryAccount) {
  throw new Error('Usage: ecs-task-definition-input.mjs <source.json> <destination.json> <service> <repository> <digest> <registry-account> [workload-env.json]')
}
if (!/^[a-z0-9]+(?:[._/-][a-z0-9]+)*$/.test(repository)) throw new Error('Invalid ECR repository.')
if (!/^sha256:[a-f0-9]{64}$/.test(digest)) throw new Error('Invalid immutable image digest.')
if (!/^\d{12}$/.test(registryAccount)) throw new Error('Invalid ECR registry account.')

const source = JSON.parse(readFileSync(sourcePath, 'utf8'))
const workloadEnv = workloadEnvPath ? JSON.parse(readFileSync(workloadEnvPath, 'utf8')) : null
if (workloadEnv !== null && (typeof workloadEnv !== 'object' || Array.isArray(workloadEnv) ||
  Object.values(workloadEnv).some((value) => typeof value !== 'string'))) {
  throw new Error('Workload environment must be an object containing only string values.')
}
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
    if (container.name !== service || workloadEnv === null) return { ...container, image: expectedImage }
    return {
      ...container,
      image: expectedImage,
      environment: Object.entries(workloadEnv).map(([name, value]) => ({ name, value })),
    }
  }
  return container
})
if (serviceContainers === 0) throw new Error(`No deployable containers found for ${service}.`)

writeFileSync(destinationPath, `${JSON.stringify(result)}\n`, { mode: 0o600 })
