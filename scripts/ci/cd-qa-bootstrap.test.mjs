import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/cd-qa.yml', 'utf8')

test('first QA release bootstraps before holding mixed Terraform and application changes', () => {
  const bootstrap = workflow.indexOf('if [[ "$bootstrap" == true')
  const infrastructureHold = workflow.indexOf('elif [[ "$infrastructure" == true')

  assert.ok(bootstrap >= 0, 'bootstrap guard must remain present')
  assert.ok(infrastructureHold > bootstrap, 'bootstrap must be evaluated before the infrastructure hold')
  assert.match(workflow, /services="\$\(jq -c '\[\.services\[\]\.key\]' \.github\/qa-services\.json\)"/)
})

test('QA deployment fails closed for catalogued services without deployment infrastructure', () => {
  assert.match(workflow, /blocked_services=.*deployable/)
  assert.match(workflow, /Complete the infrastructure block before enabling deployment/)
})
