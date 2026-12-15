import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runGuardedOperation, StaleQaReleaseError } from './qa-release-freshness.mjs'

const validatedSha = 'a'.repeat(40)
const newerSha = 'b'.repeat(40)

async function exerciseStages(staleBefore, { buildBeforeEcr = false } = {}) {
  let branchSha = validatedSha
  const invoked = []
  if (buildBeforeEcr) invoked.push('local-image-build')
  const operations = ['ecr-publish', 'terraform-apply', 'pages-publish', 'marker-create', 'marker-success']

  for (const operation of operations) {
    if (operation === staleBefore) branchSha = newerSha
    try {
      await runGuardedOperation(validatedSha, async () => branchSha, async () => invoked.push(operation))
    } catch (error) {
      assert.ok(error instanceof StaleQaReleaseError)
      return invoked
    }
  }
  return invoked
}

test('a commit arriving after prepare prevents the ECR publish and all later operations', async () => {
  assert.deepEqual(await exerciseStages('ecr-publish', { buildBeforeEcr: true }), ['local-image-build'])
})

test('a stale SHA at the ECR publication boundary prevents publication', async () => {
  assert.deepEqual(await exerciseStages('ecr-publish'), [])
})

test('a commit arriving before Terraform apply stops apply and all later operations', async () => {
  assert.deepEqual(await exerciseStages('terraform-apply'), ['ecr-publish'])
})

test('a commit arriving before Pages publication stops Pages and the release marker', async () => {
  assert.deepEqual(await exerciseStages('pages-publish'), ['ecr-publish', 'terraform-apply'])
})

test('a commit arriving before the release marker is created prevents baseline advancement', async () => {
  assert.deepEqual(await exerciseStages('marker-create'), ['ecr-publish', 'terraform-apply', 'pages-publish'])
})

test('a commit arriving after marker creation prevents a successful release status', async () => {
  assert.deepEqual(await exerciseStages('marker-success'), [
    'ecr-publish', 'terraform-apply', 'pages-publish', 'marker-create',
  ])
})

test('the guarded operation runs when the validated commit remains current', async () => {
  let invoked = false
  await runGuardedOperation(validatedSha, async () => validatedSha, async () => { invoked = true })
  assert.equal(invoked, true)
})

test('every external QA publication or mutation is executed through the freshness guard', () => {
  const cd = readFileSync('.github/workflows/cd-qa.yml', 'utf8').replaceAll('\r', '')
  const terraform = readFileSync('.github/workflows/terraform-qa.yml', 'utf8').replaceAll('\r', '')

  assert.match(cd, /qa-release-freshness\.mjs -- docker push/)
  assert.equal([...terraform.matchAll(/qa-release-freshness\.mjs -- terraform .* apply/g)].length, 2)
  assert.match(cd, /qa-release-freshness\.mjs --\s+npx --yes wrangler@4\.171\.1 pages deploy/)
  assert.match(cd, /qa-release-freshness\.mjs --capture -- gh api --method POST .*\/deployments/)
  assert.match(cd, /qa-release-freshness\.mjs -- gh api --method POST .*\/statuses/)
})

test('push and manual recovery use the intended QA SHA checks', () => {
  const cd = readFileSync('.github/workflows/cd-qa.yml', 'utf8')
  assert.match(cd, /github\.event_name == 'push' \|\| github\.event_name == 'workflow_dispatch'/)
  assert.match(cd, /if \[\[ "\$EVENT_NAME" == workflow_dispatch \]\]; then[\s\S]*?\[\[ "\$current_sha" == "\$GITHUB_SHA" \]\]/)
  assert.match(cd, /branch_sha="\$\(gh api "repos\/\$GITHUB_REPOSITORY\/branches\/qa" --jq '\.commit\.sha'\)"[\s\S]*?\[\[ "\$branch_sha" != "\$GITHUB_SHA" \]\]/)
})

test('GitHub API consumers have required permissions and the marker has only deployments write', () => {
  const cd = readFileSync('.github/workflows/cd-qa.yml', 'utf8').replaceAll('\r', '')
  const terraform = readFileSync('.github/workflows/terraform-qa.yml', 'utf8').replaceAll('\r', '')
  const planJob = terraform.match(/\n  plan:\n([\s\S]*?)\n  apply:\n/)?.[1]
  const markerJob = cd.match(/\n  record-release:\n([\s\S]*?)\n    steps:\n/)?.[1]

  assert.match(planJob ?? '', /permissions:\n\s+actions: read\n\s+contents: read/)
  assert.match(markerJob ?? '', /permissions:\n\s+contents: read\n\s+deployments: write/)
  assert.doesNotMatch(markerJob ?? '', /\bactions:/)
})
