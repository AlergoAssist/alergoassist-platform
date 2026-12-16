import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/terraform-qa.yml', 'utf8').replaceAll('\r\n', '\n')

test('workflow actions use the approved Node 24 compatible releases', () => {
  assert.doesNotMatch(workflow, /hashicorp\/setup-terraform@v3|aws-actions\/configure-aws-credentials@v5|actions\/(?:upload|download)-artifact@v[34]/)
  assert.match(workflow, /hashicorp\/setup-terraform@v4/)
  assert.match(workflow, /aws-actions\/configure-aws-credentials@v6\.3\.2/)
  assert.match(workflow, /actions\/upload-artifact@v7/)
  assert.match(workflow, /actions\/download-artifact@v8/)
  assert.match(workflow, /terraform_version: '1\.17\.2'/)
})

test('manual Terraform QA workflow requires immutable digests for active services and makes Consultation opt-in', () => {
  for (const service of ['identity', 'patient', 'appointment']) {
    assert.match(workflow, new RegExp(`${service}_digest:[\\s\\S]{0,180}required: true`))
    assert.match(workflow, new RegExp(`repository:\\"alergoassist/${service}-service\\"`))
  }
  assert.match(workflow, /consultation_digest:[\s\S]{0,180}required: false/)
  assert.match(workflow, /with_entries\(select\(\.key as \$key \| \(\$active \| index\(\$key\)\) != null\)\)/)
  assert.match(workflow, /active_services/)
})

test('manual plan job never invokes Terraform apply', () => {
  const planJob = workflow.match(/\n  plan:\n([\s\S]*?)\n  apply:\n/)
  assert.ok(planJob, 'manual plan job must remain present')
  assert.doesNotMatch(planJob[1], /terraform[^\n]*\bapply\b/)
  assert.match(planJob[1], /terraform[^\n]*\binit\b/)
  assert.match(planJob[1], /terraform[^\n]*\bplan\b/)
})

test('automatic service selection allows catalogued QA services and filters disabled Consultation', () => {
  assert.match(workflow, /\. == "identity" or \. == "patient" or \. == "appointment" or \. == "consultation"/)
  assert.match(workflow, /active catalog services/)
  assert.match(workflow, /\.key != "consultation" or \$deployment\.consultation_enabled == true/)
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

test('all Terraform QA execution paths require an explicit enabled API Gateway endpoint', () => {
  const guards = workflow.match(/\.load_balancer\.qa_pages\.enable_execute_api == true/g) ?? []
  assert.equal(guards.length, 3)
  assert.match(workflow, /QA_DEPLOYMENT_JSON must explicitly keep the QA API Gateway execute endpoint enabled\./)
})

test('production workflow is not referenced by the QA Terraform workflow', () => {
  assert.doesNotMatch(workflow, /cd-prod\.yml|terraform-prod/i)
})
