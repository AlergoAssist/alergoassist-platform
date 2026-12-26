import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const releaseWorkflow = readFileSync('.github/workflows/release-please.yml', 'utf8')
const provenanceWorkflow = readFileSync('.github/workflows/release-provenance.yml', 'utf8')
const qaWorkflow = readFileSync('.github/workflows/cd-qa.yml', 'utf8')
const terraformWorkflow = readFileSync('.github/workflows/terraform-qa.yml', 'utf8')
const ciWorkflow = readFileSync('.github/workflows/ci.yml', 'utf8')
const config = JSON.parse(readFileSync('release-please-config.json', 'utf8'))
const manifest = JSON.parse(readFileSync('.release-please-manifest.json', 'utf8'))

test('official SemVer preparation runs only from main on a biweekly schedule', () => {
  assert.match(releaseWorkflow, /schedule:/)
  assert.match(releaseWorkflow, /cron: '0 14 1,15 \* \*'/)
  assert.match(releaseWorkflow, /if: github\.ref == 'refs\/heads\/main'/)
  assert.match(releaseWorkflow, /googleapis\/release-please-action@v4/)
  assert.doesNotMatch(releaseWorkflow, /semantic-release/)
})

test('release configuration uses the root package and Conventional Commit-compatible release PRs', () => {
  assert.equal(config['release-type'], 'node')
  assert.equal(config.packages['.']['include-component-in-tag'], false)
  assert.equal(config.packages['.']['changelog-path'], 'CHANGELOG.md')
  assert.equal(manifest['.'], '0.1.0')
})

test('release provenance requires an approved main tag and successful QA digests', () => {
  assert.match(provenanceWorkflow, /types: \[published\]/)
  assert.match(provenanceWorkflow, /git merge-base --is-ancestor/)
  assert.match(provenanceWorkflow, /qa-application-release/)
  assert.match(provenanceWorkflow, /\.payload\.images/)
  assert.match(provenanceWorkflow, /sha256:\[a-f0-9\]\{64\}/)
  assert.match(provenanceWorkflow, /release-provenance\.json/)
  assert.doesNotMatch(provenanceWorkflow, /docker build|aws ecr|terraform apply/)
})

test('QA CD and direct Terraform coordinate safely without reusable-workflow deadlock', () => {
  assert.match(qaWorkflow, /group: alergoassist-qa-operations/)
  assert.match(qaWorkflow, /cancel-in-progress: false/)
  assert.match(terraformWorkflow, /delegated:\r?\n\s+type: boolean[\s\S]*?default: false/)
  assert.match(terraformWorkflow, /group: \$\{\{ inputs\.delegated && format\('qa-terraform-delegated-\{0\}', github\.run_id\) \|\| 'alergoassist-qa-operations' \}\}/)
  assert.match(terraformWorkflow, /cancel-in-progress: false/)
  assert.match(qaWorkflow, /operation: automatic\r?\n\s+delegated: true/)
  assert.doesNotMatch(terraformWorkflow, /group:\s+alergoassist-qa-operations\r?\n\s+cancel-in-progress: false/)
})

test('CI authenticates Docker Hub for Testcontainers without disabling Ryuk', () => {
  assert.match(ciWorkflow, /DOCKERHUB_USERNAME: \$\{\{ secrets\.DOCKERHUB_USERNAME \}\}/)
  assert.match(ciWorkflow, /DOCKERHUB_TOKEN: \$\{\{ secrets\.DOCKERHUB_TOKEN \}\}/)
  assert.match(ciWorkflow, /docker login docker\.io --username "\$DOCKERHUB_USERNAME" --password-stdin/)
  assert.doesNotMatch(ciWorkflow, /TESTCONTAINERS_RYUK_DISABLED|ryuk.*disabled/i)
})
