import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

const workflow = readFileSync('.github/workflows/ci.yml', 'utf8')

function jobBlock(name) {
  const match = workflow.match(new RegExp(`^  ${name}:\\r?\\n([\\s\\S]*?)(?=^  [A-Za-z0-9_-]+:\\r?$|(?![\\s\\S]))`, 'm'))
  assert.ok(match, `Missing CI job: ${name}`)
  return match[1]
}

test('backend aggregate has a stable required check and fail-closed dependencies', () => {
  const job = jobBlock('backend_validation')
  assert.match(job, /name: Backend Build and Validation/)
  assert.match(job, /if: \$\{\{ always\(\) \}\}/)
  assert.match(job, /needs: \[changes, secrets, backend_run\]/)
  assert.match(job, /CHANGES_RESULT: \$\{\{ needs\.changes\.result \}\}/)
  assert.match(job, /SECRETS_RESULT: \$\{\{ needs\.secrets\.result \}\}/)
  assert.match(job, /BACKEND_RESULT: \$\{\{ needs\.backend_run\.result \}\}/)
  assert.match(job, /BACKEND_REQUIRED: \$\{\{ needs\.changes\.outputs\.backend \}\}/)
  assert.match(job, /BACKEND_RESULT.*skipped/)
  assert.match(job, /BACKEND_RESULT.*success/)
})

test('frontend aggregate is stable and does not mask catalog or secret failures', () => {
  const job = jobBlock('frontend')
  assert.match(job, /name: Frontend Build and Validation/)
  assert.match(job, /needs: \[changes, secrets, frontend_run, frontend_desktop\]/)
  assert.match(job, /CHANGES_RESULT: \$\{\{ needs\.changes\.result \}\}/)
  assert.match(job, /SECRETS_RESULT: \$\{\{ needs\.secrets\.result \}\}/)
  assert.match(job, /FRONTEND_RESULT: \$\{\{ needs\.frontend_run\.result \}\}/)
  assert.match(job, /DESKTOP_RESULT: \$\{\{ needs\.frontend_desktop\.result \}\}/)
  assert.match(job, /FRONTEND_RESULT.*skipped.*DESKTOP_RESULT.*skipped/s)
})

test('QA CD depends on aggregate backend and frontend validation checks', () => {
  const deployJob = jobBlock('deploy-qa')
  assert.match(deployJob, /if: >-\s+\$\{\{ !cancelled\(\) &&/)
  assert.match(deployJob, /needs\.backend_validation\.result == 'success'/)
  assert.match(deployJob, /needs\.frontend\.result == 'success'/)
  assert.match(deployJob, /github\.event_name == 'push'/)
  assert.match(deployJob, /github\.ref == 'refs\/heads\/qa'/)
  assert.match(deployJob, /needs: \[backend_validation, frontend\]/)
  assert.doesNotMatch(deployJob, /needs: \[secrets, catalog, backend, frontend\]/)

  const canInvokeCd = ({ event, ref, backendResult, frontendResult, cancelled }) =>
    cancelled === false &&
    event === 'push' &&
    ref === 'refs/heads/qa' &&
    backendResult === 'success' &&
    frontendResult === 'success'

  assert.equal(canInvokeCd({ event: 'push', ref: 'refs/heads/qa', backendResult: 'success', frontendResult: 'success', cancelled: false }), true)
  assert.equal(canInvokeCd({ event: 'push', ref: 'refs/heads/qa', backendResult: 'success', frontendResult: 'success', cancelled: false }), true)
  assert.equal(canInvokeCd({ event: 'push', ref: 'refs/heads/qa', backendResult: 'failure', frontendResult: 'success', cancelled: false }), false)
  assert.equal(canInvokeCd({ event: 'push', ref: 'refs/heads/qa', backendResult: 'cancelled', frontendResult: 'success', cancelled: true }), false)
  assert.equal(canInvokeCd({ event: 'pull_request', ref: 'refs/heads/qa', backendResult: 'success', frontendResult: 'success', cancelled: false }), false)
  assert.equal(canInvokeCd({ event: 'push', ref: 'refs/heads/main', backendResult: 'success', frontendResult: 'success', cancelled: false }), false)
})
