import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/cd-prod.yml', 'utf8')

test('PROD promotion stays disabled behind owner and environment gates', () => {
  assert.match(workflow, /types: \[published\]/)
  assert.match(workflow, /name: Promote QA images to PROD \(disabled\)/)
  assert.match(workflow, /inputs\.enabled == true/)
  assert.match(workflow, /vars\.PROD_DEPLOY_ENABLED == 'true'/)
  assert.match(workflow, /github\.ref == 'refs\/heads\/main'/)
  assert.match(workflow, /github\.actor == vars\.PROD_PROMOTION_APPROVER/)
  assert.match(workflow, /PROD_RELEASE_AUTOMATION_ENABLED == 'true'/)
  assert.match(workflow, /environment: prod-approval/)
})

test('PROD promotion copies exact QA manifests without rebuilding', () => {
  assert.match(workflow, /qa-application-release/)
  assert.match(workflow, /batch-get-image/)
  assert.match(workflow, /put-image/)
  assert.match(workflow, /describe-images/)
  assert.match(workflow, /test "\$copied" = "\$digest"/)
  assert.doesNotMatch(workflow, /docker build|mvn /)
  assert.match(workflow, /imageTagMutability/)
})

test('PROD CD uses an isolated lock, sequential rollout, verification and rollback', () => {
  assert.match(workflow, /alergoassist\/prod\/operations\.lock/)
  assert.match(workflow, /Acquire -Bucket/)
  assert.match(workflow, /Release \\\r?\n/)
  assert.match(workflow, /for service in identity patient appointment/)
  assert.match(workflow, /aws ecs wait services-stable/)
  assert.match(workflow, /verify-qa-ecs\.sh/)
  assert.match(workflow, /restoring previously active task definitions/)
  assert.match(workflow, /prod-application-release/)
  assert.match(workflow, /release-tree-compatibility\.mjs/)
})

test('PROD CD requires Terraform handoff and runtime ECR account parity', () => {
  assert.match(workflow, /runtime_ecr_account_id/)
  assert.match(workflow, /runtime ECR account does not match the deployment account/)
  assert.match(workflow, /runtime_account.*PROD_AWS_ACCOUNT_ID/)
})
