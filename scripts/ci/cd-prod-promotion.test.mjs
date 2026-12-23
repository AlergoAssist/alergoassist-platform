import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/cd-prod.yml', 'utf8')

test('PROD promotion stays disabled behind owner and environment gates', () => {
  assert.match(workflow, /name: Promote QA images to PROD \(disabled\)/)
  assert.match(workflow, /inputs\.enabled == true/)
  assert.match(workflow, /vars\.PROD_DEPLOY_ENABLED == 'true'/)
  assert.match(workflow, /github\.ref == 'refs\/heads\/main'/)
  assert.match(workflow, /github\.actor == vars\.PROD_PROMOTION_APPROVER/)
  assert.match(workflow, /environment: prod-approval/)
})

test('PROD promotion copies exact QA manifests without rebuilding', () => {
  assert.match(workflow, /qa-application-release/)
  assert.match(workflow, /batch-get-image/)
  assert.match(workflow, /put-image/)
  assert.match(workflow, /describe-images/)
  assert.match(workflow, /test "\$copied" = "\$digest"/)
  assert.doesNotMatch(workflow, /docker build|npm ci|mvn /)
  assert.match(workflow, /imageTagMutability/)
})
