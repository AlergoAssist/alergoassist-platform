import { readFileSync } from 'node:fs'

const [service, revision, image, definitionsJson, ...expectedArns] = process.argv.slice(2)
const definitions = JSON.parse(definitionsJson)
const response = JSON.parse(readFileSync(0, 'utf8'))
const digest = image.split('@')[1]
const consultationEnvoyImage = process.env.CONSULTATION_ENVOY_IMAGE ?? 'envoyproxy/envoy:v1.31.0'
const consultationEnvoyDigest = consultationEnvoyImage.split('@')[1] ?? null
const names = definitions.map(({ name }) => name).sort()

if (!/^sha256:[a-f0-9]{64}$/.test(digest) || !names.includes(service) ||
    definitions.some((definition) => service !== 'consultation' || definition.name !== 'envoy'
      ? definition.image !== image
      : definition.image !== consultationEnvoyImage)) {
  throw new Error(`ECS task definition does not specify the expected immutable image for ${service}.`)
}

const tasks = response.tasks ?? []
const describedArns = tasks.map(({ taskArn }) => taskArn).sort()
if (expectedArns.length === 0 || new Set(expectedArns).size !== expectedArns.length ||
    response.failures?.length || JSON.stringify(describedArns) !== JSON.stringify(expectedArns.sort())) {
  throw new Error(`ECS did not describe all requested tasks for ${service}.`)
}

for (const task of tasks) {
  if (task.lastStatus !== 'RUNNING' || task.healthStatus !== 'HEALTHY' || task.taskDefinitionArn !== revision) {
    throw new Error(`ECS task ${task.taskArn} is not healthy and running on the expected revision.`)
  }

  const containers = task.containers ?? []
  const containerNames = containers.map(({ name }) => name).sort()
  if (JSON.stringify(containerNames) !== JSON.stringify(names) ||
      containers.some((container) => (service !== 'consultation' || container.name !== 'envoy') && container.imageDigest !== digest ||
        (service === 'consultation' && container.name === 'envoy' && consultationEnvoyDigest !== null && container.imageDigest !== consultationEnvoyDigest) ||
        (container.name === service && container.lastStatus !== 'RUNNING'))) {
    throw new Error(`ECS task ${task.taskArn} does not have the expected containers and image digest.`)
  }

  const initializer = containers.find(({ name }) => name === 'prepare-scratch')
  if (initializer?.lastStatus !== 'STOPPED' || initializer.exitCode !== 0) {
    throw new Error(`ECS task ${task.taskArn} scratch initializer did not stop with exit code 0.`)
  }
}
