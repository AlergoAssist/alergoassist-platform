import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./summarize-qa-plan.mjs', import.meta.url))
const workflow = readFileSync(fileURLToPath(new URL('../../.github/workflows/terraform-qa.yml', import.meta.url)), 'utf8')

function runSummary(plan, validatedChanges) {
  const directory = mkdtempSync(join(tmpdir(), 'qa-summary-test-'))
  const planPath = join(directory, 'plan.json')
  const validatedChangesPath = join(directory, 'validated-changes.json')
  try {
    writeFileSync(planPath, JSON.stringify(plan))
    const args = [script, planPath]
    if (validatedChanges !== undefined) {
      writeFileSync(validatedChangesPath, JSON.stringify(validatedChanges))
      args.push(validatedChangesPath)
    }
    return spawnSync(process.execPath, args, { encoding: 'utf8' })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
}

test('redacts sensitive values and identifies a non-destructive update', () => {
  const result = runSummary({
    resource_changes: [{
      address: 'aws_lb_listener_rule.origin',
      type: 'aws_lb_listener_rule',
      mode: 'managed',
      change: {
        actions: ['update'],
        before: { values: ['old-secret'], path: '/api' },
        after: { values: ['new-secret'], path: '/api' },
        before_sensitive: { values: [true], path: false },
        after_sensitive: { values: [true], path: false },
      },
    }],
  })
  assert.equal(result.status, 0, result.stderr)
  const summary = JSON.parse(result.stdout)
  assert.equal(summary.safe, true)
  assert.equal(summary.sensitive_changes, true)
  assert.equal(summary.changes[0].before.values[0], '[SENSITIVE]')
  assert.equal(summary.changes[0].after.values[0], '[SENSITIVE]')
  assert.equal(result.stdout.includes('new-secret'), false)
})

test('marks deletion and replacement plans unsafe', () => {
  const result = runSummary({
    resource_changes: [{
      address: 'aws_db_instance.patient',
      type: 'aws_db_instance',
      mode: 'managed',
      change: { actions: ['delete', 'create'], before: {}, after: {} },
    }],
  })
  assert.equal(result.status, 0, result.stderr)
  assert.equal(JSON.parse(result.stdout).safe, false)
})

test('marks an ECS task definition replacement safe only when the strict validator approved it', () => {
  const address = 'module.environment.aws_ecs_task_definition.app["identity"]'
  const plan = {
    resource_changes: [{
      address,
      type: 'aws_ecs_task_definition',
      mode: 'managed',
      change: { actions: ['delete', 'create'], before: {}, after: {} },
    }],
  }

  const rejected = runSummary(plan, [])
  assert.equal(rejected.status, 0, rejected.stderr)
  assert.equal(JSON.parse(rejected.stdout).safe, false)

  const approved = runSummary(plan, [{ address }])
  assert.equal(approved.status, 0, approved.stderr)
  assert.equal(JSON.parse(approved.stdout).safe, true)
})

test('requires every changed resource to be included in the strict validator result', () => {
  const address = 'aws_security_group_rule.unexpected'
  const result = runSummary({
    resource_changes: [{
      address,
      type: 'aws_security_group_rule',
      mode: 'managed',
      change: { actions: ['update'], before: {}, after: {} },
    }],
  }, [])

  assert.equal(result.status, 0, result.stderr)
  assert.equal(JSON.parse(result.stdout).safe, false)
})

test('manual plan and apply run the strict ECS validator before summarizing changes', () => {
  const validatedManualPlans = workflow.match(/node scripts\/ci\/validate-qa-ecs-plan\.mjs "\$work\/plan\.json"[\s\S]{0,180}node scripts\/ci\/summarize-qa-plan\.mjs "\$work\/plan\.json" "\$work\/validated-ecs\.json"/g) ?? []
  assert.equal(validatedManualPlans.length, 2)
  assert.match(workflow, /node scripts\/ci\/validate-qa-ecs-plan\.mjs "\$work\/plan\.json" <\(printf '%s' "\$IMAGE_MAP"\) <\(printf '%s' "\$CHANGED_SERVICES"\)/)
})

test('the automatic path validates the preflight plan and exits before apply when no services are selected', () => {
  const automaticJob = workflow.slice(workflow.indexOf('\n  rollout-automatic:'), workflow.indexOf('\n  plan:'))
  const validation = automaticJob.indexOf('node scripts/ci/validate-qa-ecs-plan.mjs')
  const preflight = automaticJob.indexOf('if [[ "$(jq -r \'length\' <<< "$CHANGED_SERVICES")" == 0 ]]; then')
  const apply = automaticJob.indexOf('apply -input=false -no-color -auto-approve')
  assert.ok(validation >= 0 && preflight > validation && apply > preflight)
  assert.match(automaticJob.slice(preflight, apply), /\r?\n\s+exit 0\r?\n\s+fi\r?\n/)
})

test('the workflow service filter accepts empty or unique known services and rejects duplicates or unknown services', () => {
  const filter = workflow.match(/jq -e '([^'\r\n]+)' <<< "\$CHANGED_SERVICES"/)?.[1]
  assert.ok(filter, 'Expected the workflow to validate CHANGED_SERVICES with jq')

  for (const [services, accepted] of [
    [[], true],
    [['identity', 'patient'], true],
    [['identity', 'identity'], false],
    [['identity', 'unknown'], false],
  ]) {
    const result = spawnSync('jq', ['-e', filter], { input: JSON.stringify(services), encoding: 'utf8' })
    assert.ifError(result.error)
    assert.equal(result.status, accepted ? 0 : 1, `${JSON.stringify(services)}: ${result.stderr}`)
  }
})

test('apply rejects a changed remote state and applies only the plan whose summary hash it recomputed', () => {
  assert.match(workflow, /state_meta="\$\(terraform .* state pull .*\)"[\s\S]{0,250}test "\$state_meta" = "\$expected_state"/)
  const planJob = workflow.slice(workflow.indexOf('\n  plan:'), workflow.indexOf('\n  apply:'))
  assert.match(planJob, /planned_state_meta="\$\(terraform .* state pull .*\)"[\s\S]{0,250}test "\$planned_state_meta" = "\$state_meta"/)
  const applyJob = workflow.slice(workflow.indexOf('\n  apply:'))
  const replanIndex = applyJob.indexOf('-out="$work/qa.tfplan"')
  const stateAfterPlanIndex = applyJob.indexOf('test "$planned_state_meta" = "$expected_state"')
  const hashCheckIndex = applyJob.indexOf('test "$(sha256sum "$work/summary.json"')
  const applyIndex = applyJob.indexOf('apply -input=false -no-color -auto-approve "$work/qa.tfplan"')
  assert.ok(replanIndex >= 0 && stateAfterPlanIndex > replanIndex && hashCheckIndex > stateAfterPlanIndex && applyIndex > hashCheckIndex)
  assert.match(applyJob, /expected_state="\$\(jq -c '\.state'[^\n]+\)"[\s\S]{0,350}test "\$state_meta" = "\$expected_state"/)
  assert.match(applyJob, /planned_state_meta="\$\(terraform .* state pull .*\)"[\s\S]{0,250}test "\$planned_state_meta" = "\$expected_state"/)
  assert.match(applyJob, /jq -e '\.safe == true and \.sensitive_changes == false'/)
})
