import { readFileSync } from 'node:fs'

const planPath = process.argv[2]
if (!planPath) throw new Error('Usage: summarize-qa-plan.mjs <plan.json> [validated-ecs-changes.json]')
const plan = JSON.parse(readFileSync(planPath, 'utf8'))
const validatedChangesPath = process.argv[3]
let validatedAddresses = null
if (validatedChangesPath) {
  const validatedChanges = JSON.parse(readFileSync(validatedChangesPath, 'utf8'))
  if (!Array.isArray(validatedChanges) || validatedChanges.some((change) => typeof change.address !== 'string')) {
    throw new Error('The validated ECS change list is invalid.')
  }
  validatedAddresses = new Set(validatedChanges.map((change) => change.address))
}

function sanitize(value, sensitive, unknown) {
  if (sensitive === true) return '[SENSITIVE]'
  if (unknown === true) return '[UNKNOWN]'
  if (Array.isArray(value)) {
    return value.map((item, index) => sanitize(item, sensitive?.[index], unknown?.[index]))
  }
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [
      key,
      sanitize(item, sensitive?.[key], unknown?.[key]),
    ]))
  }
  return value
}

function containsSensitive(mask) {
  if (mask === true) return true
  if (Array.isArray(mask)) return mask.some(containsSensitive)
  if (mask && typeof mask === 'object') return Object.values(mask).some(containsSensitive)
  return false
}

const changes = (plan.resource_changes ?? [])
  .filter((resource) => resource.mode === 'managed' && !['no-op', 'read'].includes(resource.change.actions.join(',')))
  .map((resource) => {
    const actions = resource.change.actions
    const safe = validatedAddresses
      ? validatedAddresses.has(resource.address)
      : actions.every((action) => ['create', 'update'].includes(action))
    return {
      address: resource.address,
      type: resource.type,
      actions,
      safe,
      sensitive_changes: containsSensitive(resource.change.before_sensitive) || containsSensitive(resource.change.after_sensitive),
      before: sanitize(resource.change.before, resource.change.before_sensitive, resource.change.before_unknown),
      after: sanitize(resource.change.after, resource.change.after_sensitive, resource.change.after_unknown),
    }
  })
  .sort((left, right) => left.address.localeCompare(right.address))

process.stdout.write(`${JSON.stringify({ safe: changes.every((change) => change.safe), sensitive_changes: changes.some((change) => change.sensitive_changes), changes })}\n`)
