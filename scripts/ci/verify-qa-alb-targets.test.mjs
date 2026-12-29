import test from 'node:test'
import assert from 'node:assert/strict'
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'

const bash = process.env.QA_TEST_BASH || 'bash'
const script = 'scripts/ci/verify-qa-alb-targets.sh'
const targetGroups = JSON.stringify({ identity: 'arn:aws:elasticloadbalancing:targetgroup/identity' })

function runScenario(scenario) {
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-alb-fixture-'))
  const mock = join(directory, 'aws')
  const state = join(directory, 'calls')
  writeFileSync(mock, `#!/usr/bin/env bash
set -euo pipefail
case "$1 $2" in
  "ecs list-tasks") printf '%s\\n' arn:task:identity ;;
  "ecs describe-tasks") printf '%s\\n' '{"tasks":[{"attachments":[{"details":[{"name":"privateIPv4Address","value":"10.0.0.2"}]}]}]}' ;;
  "elbv2 describe-target-health")
    count=0
    [[ -f "$MOCK_CALLS" ]] && count=$(<"$MOCK_CALLS")
    count=$((count + 1)); printf '%s' "$count" > "$MOCK_CALLS"
    case "$MOCK_SCENARIO" in
      healthy) printf '%s\\n' '{"TargetHealthDescriptions":[{"Target":{"Id":"10.0.0.2"},"TargetHealth":{"State":"healthy"}}]}' ;;
      draining) printf '%s\\n' '{"TargetHealthDescriptions":[{"Target":{"Id":"10.0.0.1"},"TargetHealth":{"State":"draining"}},{"Target":{"Id":"10.0.0.2"},"TargetHealth":{"State":"healthy"}}]}' ;;
      initial) if ((count < 2)); then printf '%s\\n' '{"TargetHealthDescriptions":[{"Target":{"Id":"10.0.0.2"},"TargetHealth":{"State":"initial"}}]}'; else printf '%s\\n' '{"TargetHealthDescriptions":[{"Target":{"Id":"10.0.0.2"},"TargetHealth":{"State":"healthy"}}]}'; fi ;;
      null) printf '%s\\n' '{"TargetHealthDescriptions":null}' ;;
      empty) printf '%s\\n' '{"TargetHealthDescriptions":[]}' ;;
      missing) printf '%s\\n' '{}' ;;
      unhealthy) printf '%s\\n' '{"TargetHealthDescriptions":[{"Target":{"Id":"10.0.0.2"},"TargetHealth":{"State":"unhealthy"}}]}' ;;
      invalid) printf '%s\\n' '{' ;;
      cli-error) printf '%s\\n' 'AccessDenied' >&2; exit 17 ;;
      timeout) sleep 2 ;;
    esac ;;
esac
`)
  chmodSync(mock, 0o755)
  const result = spawnSync(bash, [script, 'alergoassist-qa', targetGroups], {
    cwd: process.cwd(),
    encoding: 'utf8',
    env: {
      ...process.env,
      AWS_CLI: mock,
      MOCK_SCENARIO: scenario,
      MOCK_CALLS: state,
      ALB_TARGET_HEALTH_ATTEMPTS: scenario === 'initial' ? '3' : '2',
      ALB_TARGET_HEALTH_SLEEP_SECONDS: '0',
      AWS_CLI_TIMEOUT_SECONDS: scenario === 'timeout' ? '1' : '5',
    },
  })
  rmSync(directory, { recursive: true, force: true })
  return result
}

test('accepts healthy current targets and ignores an old draining target', () => {
  assert.equal(runScenario('healthy').status, 0)
  assert.equal(runScenario('draining').status, 0)
})

test('retries initial target state and then accepts healthy current targets', () => {
  const result = runScenario('initial')
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stderr, /retrying/)
})

test('fails closed for null, empty, missing, invalid, unhealthy and AWS error responses', () => {
  for (const scenario of ['null', 'empty', 'missing', 'invalid', 'cli-error', 'timeout']) {
    const result = runScenario(scenario)
    assert.notEqual(result.status, 0, `${scenario} must fail`)
  }
  const unhealthy = runScenario('unhealthy')
  assert.notEqual(unhealthy.status, 0)
})
