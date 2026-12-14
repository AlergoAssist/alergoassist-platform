import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/terraform-qa.yml', 'utf8').replaceAll('\r\n', '\n')

test('manual Terraform QA workflow requires all four immutable service digests', () => {
  for (const service of ['identity', 'patient', 'appointment', 'consultation']) {
    assert.match(workflow, new RegExp(`${service}_digest:[\\s\\S]{0,180}required: true`))
    assert.match(workflow, new RegExp(`repository:\\"alergoassist/${service}-service\\"`))
  }
  assert.match(workflow, /\[\"identity\",\"patient\",\"appointment\",\"consultation\"\]/)
})

test('manual plan job never invokes Terraform apply', () => {
  const planJob = workflow.match(/\n  plan:\n([\s\S]*?)\n  apply:\n/)
  assert.ok(planJob, 'manual plan job must remain present')
  assert.doesNotMatch(planJob[1], /terraform[^\n]*\bapply\b/)
  assert.match(planJob[1], /terraform[^\n]*\binit\b/)
  assert.match(planJob[1], /terraform[^\n]*\bplan\b/)
})

test('automatic service selection allows all four catalogued QA services', () => {
  assert.match(workflow, /\. == "identity" or \. == "patient" or \. == "appointment" or \. == "consultation"/)
  assert.match(workflow, /keys \| sort\) == \["appointment","consultation","identity","patient"\]/)
})

test('automatic Consultation selection requires catalog deployment and explicit enablement', () => {
  assert.match(workflow, /index\("consultation"\) != null/)
  assert.match(workflow, /\.deployable == true/)
  assert.match(workflow, /\.consultation_enabled == true/)
  assert.match(workflow, /all service image dependencies/)
})

test('manual plan and apply cannot enable Consultation while the catalog blocks it', () => {
  const guards = workflow.match(/Consultation cannot be enabled while deployable=false in the QA catalog\./g) ?? []
  assert.equal(guards.length, 2)
  assert.match(workflow, /consultation_enabled == true/)
})

test('production workflow is not referenced by the QA Terraform workflow', () => {
  assert.doesNotMatch(workflow, /cd-prod\.yml|terraform-prod/i)
})
