import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/terraform-qa.yml', 'utf8').replaceAll('\r\n', '\n')

test('manual Terraform QA workflow requires all three immutable service digests', () => {
  for (const service of ['identity', 'patient', 'appointment']) {
    assert.match(workflow, new RegExp(`${service}_digest:[\\s\\S]{0,180}required: true`))
    assert.match(workflow, new RegExp(`repository:\\"alergoassist/${service}-service\\"`))
  }
  assert.match(workflow, /\[\"identity\",\"patient\",\"appointment\"\]/)
})

test('manual plan job never invokes Terraform apply', () => {
  const planJob = workflow.match(/\n  plan:\n([\s\S]*?)\n  apply:\n/)
  assert.ok(planJob, 'manual plan job must remain present')
  assert.doesNotMatch(planJob[1], /terraform[^\n]*\bapply\b/)
  assert.match(planJob[1], /terraform[^\n]*\binit\b/)
  assert.match(planJob[1], /terraform[^\n]*\bplan\b/)
})

test('automatic service selection allows only the three QA services', () => {
  assert.match(workflow, /\. == "identity" or \. == "patient" or \. == "appointment"/)
  assert.match(workflow, /keys \| sort\) == \["appointment","identity","patient"\]/)
})

test('production workflow is not referenced by the QA Terraform workflow', () => {
  assert.doesNotMatch(workflow, /cd-prod\.yml|terraform-prod/i)
})
