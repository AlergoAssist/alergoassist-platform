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
  assert.match(workflow, /QA deployment will skip CI-only service\(s\)/)
  assert.match(workflow, /services="\$\(jq -c --argjson selected "\$services"/)
})

test('Consultation cannot block the deployable services selected in the same change', () => {
  assert.match(workflow, /options: \[none, both, identity, patient, appointment, consultation\]/)
  assert.match(workflow, /consultation\) services='\["consultation"\]'/)
  assert.match(workflow, /functionalPrerequisites/)
})

test('prepare evaluates prerequisites on the bound service, not the catalog root', () => {
  assert.match(workflow, /\$service\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.doesNotMatch(workflow, /\n\s+\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.match(workflow, /invalid functionalPrerequisites property; refusing to evaluate release gates/)
})

test('prepare treats deployable=false as a hard skip and never coalesces it to true', () => {
  assert.match(workflow, /\(\.deployable == false\)/)
  assert.match(workflow, /\.deployable != false\)/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == false/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == true/)
})
