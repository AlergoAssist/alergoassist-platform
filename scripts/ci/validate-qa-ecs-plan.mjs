import { readFileSync } from 'node:fs'

const [planPath, imagesPath, servicesPath, validationMode = 'automatic'] = process.argv.slice(2)
if (!planPath || !imagesPath || !servicesPath) {
  throw new Error('Usage: validate-qa-ecs-plan.mjs <plan.json> <images.json> <services.json> [automatic|manual|manual-inactive]')
}
if (!['automatic', 'manual', 'manual-inactive'].includes(validationMode)) {
  throw new Error('Validation mode must be automatic, manual or manual-inactive.')
}

const plan = JSON.parse(readFileSync(planPath, 'utf8'))
const images = JSON.parse(readFileSync(imagesPath, 'utf8'))
const services = JSON.parse(readFileSync(servicesPath, 'utf8'))
const sharedAwsAccountId = process.env.SHARED_AWS_ACCOUNT_ID
if (!/^\d{12}$/.test(sharedAwsAccountId ?? '')) {
  throw new Error('SHARED_AWS_ACCOUNT_ID must be a twelve-digit AWS account ID.')
}
const consultationEnvoyImage = process.env.CONSULTATION_ENVOY_IMAGE ?? 'envoyproxy/envoy:v1.31.0'
const validConsultationEnvoyImage = consultationEnvoyImage === 'envoyproxy/envoy:v1.31.0' ||
  new RegExp(`^${sharedAwsAccountId}\\.dkr\\.ecr\\.us-east-1\\.amazonaws\\.com/[a-z0-9]+(?:[._/-][a-z0-9]+)*@sha256:[a-f0-9]{64}$`).test(consultationEnvoyImage)
if (!validConsultationEnvoyImage) throw new Error('CONSULTATION_ENVOY_IMAGE must be the approved legacy image or an immutable Shared ECR image.')

const supportedServices = ['appointment', 'consultation', 'identity', 'notification', 'patient']
const imageKeys = Object.keys(images).sort()
const allowedImageKeys = [
  ['identity', 'patient'],
  ['appointment', 'identity', 'patient'],
  ['identity', 'notification', 'patient'],
  ['appointment', 'identity', 'notification', 'patient'],
  ['appointment', 'consultation', 'identity', 'patient'],
  ['appointment', 'consultation', 'identity', 'notification', 'patient'],
]
if (!allowedImageKeys.some((allowed) => JSON.stringify(imageKeys) === JSON.stringify(allowed))) {
  throw new Error('The image map must contain Identity and Patient, with optional Appointment, Consultation and Notification.')
}
if (!Array.isArray(services) || services.some((service) => !supportedServices.includes(service)) || new Set(services).size !== services.length) {
  throw new Error('Changed services must be a unique subset of Identity, Patient, Appointment, Consultation and Notification.')
}

const allowedTaskActions = new Set(['["delete","create"]', '["create","delete"]'])
const byService = new Map(services.map((service) => [service, { task: null, service: null }]))
const actionable = (plan.resource_changes ?? []).filter(
  (change) => change.mode === 'managed' && !['no-op', 'read'].includes(change.change.actions.join(',')),
)

function serviceFromAddress(address, resourceType) {
  const match = address.match(new RegExp(`(?:^|\\.)${resourceType}\\.app\\["([^"\\]]+)"\\]$`))
  return match?.[1] ?? null
}

function parseContainers(value, address) {
  try {
    const containers = JSON.parse(value)
    if (!Array.isArray(containers) || containers.length === 0) throw new Error('empty container list')
    return containers
  } catch {
    throw new Error(`Cannot validate container definitions for ${address}.`)
  }
}

function sortedContainers(containers) {
  return containers
    .map((container) => ({ ...container }))
    .sort((left, right) => left.name.localeCompare(right.name))
}

function normalizedContainers(containers) {
  return sortedContainers(containers)
    .map((container) => ({ ...container, image: '<image>' }))
}

function withoutKeys(value, excluded) {
  return Object.fromEntries(Object.entries(value ?? {}).filter(([key]) => !excluded.has(key)))
}

function containsTrue(mask) {
  if (mask === true) return true
  if (Array.isArray(mask)) return mask.some(containsTrue)
  if (mask && typeof mask === 'object') return Object.values(mask).some(containsTrue)
  return false
}

function unknownAttributeNames(beforeMask, afterMask, ignoredAfter) {
  const names = new Set()
  for (const mask of [beforeMask, afterMask === true ? true : withoutKeys(afterMask, ignoredAfter)]) {
    if (mask === true) names.add('<entire resource>')
    for (const [name, value] of Object.entries(mask ?? {})) {
      if (containsTrue(value)) names.add(name)
    }
  }
  return [...names].sort()
}

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical)
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().map((key) => [key, canonical(value[key])]))
  }
  return value
}

function equal(left, right) {
  return JSON.stringify(canonical(left)) === JSON.stringify(canonical(right))
}

const summary = []
const persistentTypes = new Set([
  'aws_db_instance', 'aws_secretsmanager_secret', 'aws_s3_bucket', 'aws_vpc', 'aws_subnet',
  'aws_route_table', 'aws_route', 'aws_vpc_peering_connection', 'aws_vpc_peering_connection_accepter',
  'aws_ecr_repository', 'aws_acm_certificate', 'aws_route53_zone', 'aws_route53_record',
  'aws_security_group', 'aws_security_group_rule', 'aws_vpc_security_group_ingress_rule',
  'aws_vpc_security_group_egress_rule',
])
const operationalAddresses = [
  /^module\.platform\.terraform_data\.contract$/,
  /^module\.environment(?:\.module\.app_cluster)?\.terraform_data\.guardrails$/,
  /^module\.environment(?:\.module\.[^.]+)*\.aws_ecs_(?:service|task_definition)\.app\["[^"].+"\]$/,
  /^module\.environment(?:\.module\.app_cluster)?\.aws_(?:autoscaling_group\.this|launch_template\.this|ecs_capacity_provider\.this)\[0\]$/,
  /^module\.environment\.module\.load_balancer\.aws_(?:lb\.app|lb_listener\.(?:internal_discovery|qa_discovery|https)|lb_target_group\.app)\[?.*$/,
  /^module\.environment\.module\.load_balancer\.aws_(?:security_group\.alb|vpc_security_group_(?:egress_rule\.alb_to_app|ingress_rule\.app_from_alb))\[?.*$/,
  /^module\.environment\.aws_vpc_security_group_(?:ingress_rule\.(?:alb_from_bastion|alb_from_patient|alb_from_service)|egress_rule\.(?:patient_to_alb|service_to_alb))\[?.*$/,
  /^module\.environment\.aws_route53_record\.discovery\["[^"]+"\]$/,
  /^module\.environment\.module\.security\.aws_vpc_security_group_egress_rule\.internet_https\["(?:appointment|consultation|identity|notification|patient)"\]$/,
  /^module\.environment\.module\.parameters\.aws_ssm_parameter\.contract\["(?:runtime\/qa_mode|ecs\/(?:cluster_name|capacity_provider_name|autoscaling_group_name)|alb\/(?:arn|dns_name|target_group_arns))"\]$/,
  /^module\.environment\.module\.network\.aws_(?:nat_gateway\.this|eip\.nat|route\.(?:nat|public_nat_default)|route_table\.(?:public_nat)|route_table_association\.(?:public_nat)|subnet\.public_nat|internet_gateway\.nat)\[0\]$/,
  /^module\.environment\.aws_(?:vpc_endpoint\.s3|vpc_security_group_(?:egress_rule\.app_to_s3))\[?.*$/,
]
function isOperationalAddress(address) {
  return operationalAddresses.some((pattern) => pattern.test(address))
}
function validateManualInfrastructureChange(change, actionKey) {
  if (!isOperationalAddress(change.address)) {
    throw new Error(`Persistent infrastructure change is not allowed by the manual validator: ${change.address} ${actionKey}`)
  }
  const allowedActions = validationMode === 'manual-inactive'
    ? new Set(['["create"]', '["update"]', '["delete"]'])
    : new Set(['["create"]', '["update"]'])
  if (!allowedActions.has(actionKey)) {
    throw new Error(`Unsafe manual infrastructure transition: ${change.address} ${actionKey}`)
  }
  if (validationMode === 'manual-inactive' && actionKey !== '["create"]' && actionKey !== '["update"]') {
    if (change.type === 'aws_autoscaling_group' &&
        (change.change.before?.desired_capacity !== 0 || change.change.before?.min_size !== 0)) {
      throw new Error(`QA inactive cannot remove an ASG with non-zero capacity: ${change.address}`)
    }
    if (change.type === 'aws_ecs_service' && change.change.before?.desired_count !== 0) {
      throw new Error(`QA inactive cannot remove a running ECS service: ${change.address}`)
    }
    if (change.type === 'aws_ecs_task_definition') {
      throw new Error(`QA inactive cannot remove an ECS task definition owned by the bootstrap: ${change.address}`)
    }
  }
}
if (validationMode === 'automatic' && services.length === 0 && actionable.length > 0) {
  throw new Error('A frontend-only release requires a no-op Terraform plan; infrastructure changes need the controlled Terraform path.')
}
for (const change of actionable) {
  const actionKey = JSON.stringify(change.change.actions)
  if (containsTrue(change.change.before_sensitive) || containsTrue(change.change.after_sensitive)) {
    throw new Error(`Sensitive resource changes are not allowed: ${change.address}.`)
  }
  if (validationMode === 'manual-inactive' && isOperationalAddress(change.address) &&
      change.type === 'aws_ecs_service' &&
      actionKey === '["delete"]') {
    if (change.type === 'aws_ecs_service' && change.change.before?.desired_count !== 0) {
      throw new Error(`QA inactive cannot remove a running ECS service: ${change.address}`)
    }
    summary.push({ address: change.address, type: change.type, actions: change.change.actions })
    continue
  }
  if (change.type === 'aws_ecs_task_definition') {
    const service = serviceFromAddress(change.address, change.type)
    if (!service || !byService.has(service) || !allowedTaskActions.has(actionKey)) {
      throw new Error(`Unexpected or unsafe task definition change: ${change.address} ${actionKey}`)
    }
    if (byService.get(service).task) throw new Error(`Duplicate task definition change for ${service}.`)
    const before = change.change.before
    const after = change.change.after
    if (!before || !after) throw new Error(`Task definition must be updated in place for ${service}.`)
    const ignored = new Set(['container_definitions', 'arn', 'arn_without_revision', 'id', 'revision'])
    const unknown = unknownAttributeNames(change.change.before_unknown, change.change.after_unknown, ignored)
    if (unknown.length > 0) {
      throw new Error(`Task definition contains unknown non-image settings for ${service}: ${unknown.join(', ')}.`)
    }
    if (!equal(withoutKeys(before, ignored), withoutKeys(after, ignored))) {
      throw new Error(`Task definition settings changed beyond container images for ${service}.`)
    }
    const oldContainers = sortedContainers(parseContainers(before.container_definitions, change.address))
    const newContainers = sortedContainers(parseContainers(after.container_definitions, change.address))
    if (JSON.stringify(normalizedContainers(oldContainers)) !== JSON.stringify(normalizedContainers(newContainers))) {
      throw new Error(`Container settings changed beyond image references for ${service}.`)
    }
    if (!newContainers.some((container, index) => container.image !== oldContainers[index].image)) {
      throw new Error(`Task definition replacement for ${service} does not change an image.`)
    }
    const expected = images[service]
    if (!expected || !/^[a-z0-9]+(?:[._/-][a-z0-9]+)*$/.test(expected.repository) || !/^sha256:[a-f0-9]{64}$/.test(expected.digest)) {
      throw new Error(`Missing or invalid immutable image digest for ${service}.`)
    }
    const expectedImage = `${sharedAwsAccountId}.dkr.ecr.us-east-1.amazonaws.com/${expected.repository}@${expected.digest}`
    const invalidImages = newContainers.filter((container) => {
      if (service === 'consultation' && container.name === 'envoy') {
        return container.image !== consultationEnvoyImage
      }
      return container.image !== expectedImage
    })
    if (invalidImages.length > 0) {
      throw new Error(`Planned image for ${service} does not match its published digest.`)
    }
    byService.get(service).task = change
    summary.push({ address: change.address, actions: change.change.actions, service, after_images: newContainers.map(({ name, image }) => ({ name, image })) })
  } else if (change.type === 'aws_ecs_service') {
    const service = serviceFromAddress(change.address, change.type)
    if (!service || !byService.has(service) || actionKey !== '["update"]') {
      throw new Error(`Unexpected or unsafe ECS service change: ${change.address} ${actionKey}`)
    }
    if (byService.get(service).service) throw new Error(`Duplicate ECS service change for ${service}.`)
    const ignored = new Set(['task_definition'])
    const unknown = unknownAttributeNames(change.change.before_unknown, change.change.after_unknown, ignored)
    if (unknown.length > 0) {
      throw new Error(`ECS service contains unknown settings beyond its task definition for ${service}: ${unknown.join(', ')}.`)
    }
    const capacityOnly = validationMode !== 'automatic' &&
      Number.isInteger(change.change.before?.desired_count) && Number.isInteger(change.change.after?.desired_count) &&
      [0, 1].includes(change.change.before.desired_count) && [0, 1].includes(change.change.after.desired_count) &&
      change.change.before.desired_count !== change.change.after.desired_count &&
      equal(withoutKeys(change.change.before, new Set(['task_definition', 'desired_count'])),
        withoutKeys(change.change.after, new Set(['task_definition', 'desired_count'])))
    if (capacityOnly) {
      summary.push({ address: change.address, actions: change.change.actions, service, capacity_transition: [change.change.before.desired_count, change.change.after.desired_count] })
      continue
    }
    const previousTaskDefinition = change.change.before?.task_definition
    const nextTaskDefinition = change.change.after?.task_definition
    const nextTaskDefinitionUnknown = change.change.after_unknown?.task_definition === true
    if (typeof previousTaskDefinition !== 'string' || previousTaskDefinition.length === 0 ||
      (!nextTaskDefinitionUnknown &&
        (typeof nextTaskDefinition !== 'string' || nextTaskDefinition.length === 0 || nextTaskDefinition === previousTaskDefinition))) {
      throw new Error(`ECS service task definition does not advance to a new revision for ${service}.`)
    }
    if (!equal(withoutKeys(change.change.before, ignored), withoutKeys(change.change.after, ignored))) {
      throw new Error(`ECS service settings changed beyond task definition for ${service}.`)
    }
    byService.get(service).service = change
    summary.push({ address: change.address, actions: change.change.actions, service })
  } else {
    if (validationMode === 'automatic') {
      throw new Error(`Unexpected or unsafe infrastructure change: ${change.address} ${actionKey}`)
    }
    validateManualInfrastructureChange(change, actionKey)
    summary.push({ address: change.address, type: change.type, actions: change.change.actions })
  }
}

for (const [service, changes] of byService) {
  if (validationMode === 'manual-inactive' && changes.task === null && changes.service === null) continue
  if (Boolean(changes.task) !== Boolean(changes.service)) {
    throw new Error(`Task definition and ECS service changes must be paired for ${service}.`)
  }
}

process.stdout.write(`${JSON.stringify(summary.sort((left, right) => left.address.localeCompare(right.address)))}\n`)
