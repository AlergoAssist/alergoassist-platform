import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./summarize-qa-plan.mjs', import.meta.url))

function runSummary(plan) {
  const directory = mkdtempSync(join(tmpdir(), 'qa-summary-test-'))
  const planPath = join(directory, 'plan.json')
  try {
    writeFileSync(planPath, JSON.stringify(plan))
    return spawnSync(process.execPath, [script, planPath], { encoding: 'utf8' })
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
