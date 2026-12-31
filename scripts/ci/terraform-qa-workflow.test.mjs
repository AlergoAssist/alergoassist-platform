import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'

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
  assert.match(workflow, /\.key != "consultation" or \$deployment\.consultation_deployable == true/)
  assert.match(workflow, /\.key != "notification" or \(\(\$deployment\.notification_enabled \/\/ false\) == true and \(\$deployment\.notification_deployable \/\/ false\) == true\)/)
})

test('automatic Consultation selection requires catalog deployment and explicit enablement', () => {
  assert.match(workflow, /index\("consultation"\) != null/)
  assert.match(workflow, /\.deployable == true/)
  assert.match(workflow, /\.consultation_enabled == true/)
  assert.match(workflow, /all service image dependencies/)
})

test('Consultation Envoy uses an immutable Shared ECR image in every Terraform path', () => {
  assert.equal((workflow.match(/CONSULTATION_ENVOY_IMAGE=/g) ?? []).length, 4)
  assert.equal((workflow.match(/\.consultation_envoy_image/g) ?? []).length, 4)
  assert.match(workflow, /CONSULTATION_ENVOY_IMAGE.*sha256:\[a-f0-9\]\{64\}/)
  assert.match(workflow, /export CONSULTATION_ENVOY_IMAGE/)
})

test('manual plan and apply separate inactive preparation from catalog deployment authorization', () => {
  const guards = workflow.match(/if jq -e '\.consultation_deployable == true'[\s\S]*?\n          fi/g) ?? []
  assert.equal(guards.length, 2)
  for (const guard of guards) {
    assert.match(guard, /\.consultation_deployable == true/)
    assert.match(guard, /\.github\/qa-services\.json/)
    assert.match(guard, /select\(\.key == "consultation" and \.deployable == true\)/)
  }
})

test('QA Pages is optional and its execute endpoint is guarded when configured', () => {
  const guards = workflow.match(/Configured QA Pages requires the QA API Gateway execute endpoint to remain enabled\./g) ?? []
  assert.equal(guards.length, 3)
  assert.equal((workflow.match(/\.load_balancer\.qa_pages\? \/\/ null/g) ?? []).length, 3)
  assert.doesNotMatch(workflow, /QA_DEPLOYMENT_JSON must explicitly keep the QA API Gateway execute endpoint enabled\./)

  const pagesContract = (deployment) => deployment.load_balancer?.qa_pages == null || deployment.load_balancer.qa_pages.enable_execute_api === true
  assert.equal(pagesContract({ runtime: 'none', qa_mode: 'inactive' }), true)
  assert.equal(pagesContract({ load_balancer: { qa_pages: { enable_execute_api: true } } }), true)
  assert.equal(pagesContract({ load_balancer: { qa_pages: { enable_execute_api: false } } }), false)
  assert.equal(pagesContract({ load_balancer: { qa_pages: {} } }), false)
})

test('production workflow is not referenced by the QA Terraform workflow', () => {
  assert.doesNotMatch(workflow, /cd-prod\.yml|terraform-prod/i)
})

test('all Terraform QA shell blocks pass bash syntax validation', () => {
  const lines = workflow.split('\n')
  const blocks = []
  for (let index = 0; index < lines.length; index += 1) {
    if (lines[index] !== '        run: |') continue
    const body = []
    index += 1
    while (index < lines.length && (lines[index].startsWith('          ') || lines[index].trim() === '')) {
      body.push(lines[index].startsWith('          ') ? lines[index].slice(10) : '')
      index += 1
    }
    index -= 1
    blocks.push(body.join('\n'))
  }

  assert.ok(blocks.length > 0, 'workflow must contain shell run blocks')
  const bash = process.env.QA_TEST_BASH ?? (process.platform === 'win32' ? 'C:/Program Files/Git/bin/bash.exe' : 'bash')
  const directory = mkdtempSync(join(tmpdir(), 'terraform-qa-shell-'))
  try {
    blocks.forEach((block, index) => {
      const scriptPath = join(directory, `block-${index + 1}.sh`)
      writeFileSync(scriptPath, `${block}\n`)
      const result = spawnSync(bash, ['-n', scriptPath], { encoding: 'utf8' })
      assert.equal(result.error, undefined, result.error?.message)
      assert.equal(result.status, 0, `Shell block ${index + 1} is invalid:\n${result.stderr}`)
    })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
})
