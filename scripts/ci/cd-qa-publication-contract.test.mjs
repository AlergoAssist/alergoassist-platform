import test from 'node:test'
import assert from 'node:assert/strict'
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { spawn, spawnSync } from 'node:child_process'

const repositoryRoot = resolve('.')
const workflow = readFileSync('.github/workflows/cd-qa.yml', 'utf8').replaceAll('\r', '')
const sha = 'a'.repeat(40)
const newerSha = 'b'.repeat(40)

function stepRun(name) {
  const marker = `      - name: ${name}\n`
  const start = workflow.indexOf(marker)
  assert.notEqual(start, -1, `workflow step not found: ${name}`)
  const nextStep = workflow.indexOf('\n      - name:', start + marker.length)
  const jobMatch = workflow.slice(start + marker.length).match(/\n  [a-z0-9-]+:\n/)
  const nextJob = jobMatch ? start + marker.length + jobMatch.index : -1
  const ends = [nextStep, nextJob].filter((index) => index >= 0)
  const end = ends.length > 0 ? Math.min(...ends) : -1
  const block = workflow.slice(start, end < 0 ? workflow.length : end)
  const lines = block.split('\n')
  const runIndex = lines.findIndex((line) => line.startsWith('        run:'))
  assert.notEqual(runIndex, -1, `run block not found: ${name}`)
  const folded = lines[runIndex].includes('>')
  const runLines = lines.slice(runIndex + 1)
    .filter((line) => line.startsWith('          '))
    .map((line) => line.slice(10))
  return folded ? runLines.join(' ') : runLines.join('\n')
}

function commandShell() {
  return process.env.QA_TEST_BASH ?? (process.platform === 'win32' ? 'C:/Program Files/Git/bin/bash.exe' : 'bash')
}

function writeExecutable(path, source) {
  writeFileSync(path, source)
  chmodSync(path, 0o755)
}

function startGithubApi(branchSha) {
  const port = 18000 + Math.floor(Math.random() * 1000)
  const server = spawn(process.execPath, ['-e', `
    const http = require('node:http')
    const sha = process.argv[1]
    http.createServer((request, response) => {
      if (request.url === '/repos/example/alergoassist/branches/qa') {
        response.setHeader('content-type', 'application/json')
        response.end(JSON.stringify({ commit: { sha } }))
      } else {
        response.statusCode = 404
        response.end()
      }
    }).listen(Number(process.argv[2]), '127.0.0.1')
  `, branchSha, String(port)], { stdio: ['ignore', 'ignore', 'inherit'] })
  return { server, apiUrl: `http://127.0.0.1:${port}` }
}

function runBash(script, cwd, env) {
  return spawnSync(commandShell(), ['-c', script], {
    cwd,
    env: { ...process.env, ...env },
    encoding: 'utf8',
  })
}

function mockTools(directory, logPath) {
  mkdirSync(directory, { recursive: true })
  writeExecutable(join(directory, 'aws'), `#!/usr/bin/env bash
set -euo pipefail
printf 'aws %s\\n' "$*" >> "$MOCK_LOG"
[[ "$1 $2 $3" == 's3 sync dist' ]]
[[ "$4" == "s3://$WEB_BUCKET" ]]
[[ "\${MOCK_AWS_FAIL:-false}" != true ]]
`)
  writeExecutable(join(directory, 'curl'), `#!/usr/bin/env bash
set -euo pipefail
[[ "\${MOCK_CURL_FAIL:-false}" != true ]]
headers=''
previous=''
for argument in "$@"; do
  if [[ "$previous" == '-D' ]]; then headers="$argument"; fi
  previous="$argument"
done
if [[ -n "$headers" ]]; then
  printf 'access-control-allow-origin: %s\\r\\n' "$SITE_URL" > "$headers"
  printf '401'
fi
`)
  writeExecutable(join(directory, 'gh'), `#!/usr/bin/env bash
set -euo pipefail
printf 'gh %s\\n' "$*" >> "$MOCK_LOG"
[[ "\${MOCK_GH_FAIL:-false}" != true ]]
if [[ "$*" == *'/deployments'* && "$*" != *'/statuses'* ]]; then printf 'deployment-123'; fi
`)
}

function baseEnvironment(toolDirectory, logPath, apiUrl, currentSha = sha) {
  return {
    PATH: `${toolDirectory}${process.platform === 'win32' ? ';' : ':'}${process.env.PATH}`,
    GITHUB_SHA: currentSha,
    GITHUB_REPOSITORY: 'example/alergoassist',
    GH_TOKEN: 'test-token',
    GITHUB_API_URL: apiUrl,
    WEB_BUCKET: 'alergoassist-qa-web-123456789012',
    API_ORIGIN: 'https://api.example.test',
    SITE_URL: 'http://alergoassist-qa-web-123456789012.s3-website-us-east-1.amazonaws.com',
    RUNNER_TEMP: toolDirectory,
    MOCK_LOG: logPath,
    IMAGE_MAP: '{}',
    DEPLOYED_SERVICES: '[]',
    FRONTEND_DEPLOYED: 'true',
  }
}

test('the real publish-web command supplies freshness credentials and rejects stale or missing credentials', async () => {
  const publishStart = workflow.indexOf('      - name: Publish the QA S3 Website only while this commit is current\n')
  const publishEnd = workflow.indexOf('\n      - name:', publishStart + 1)
  const publishDeclaration = workflow.slice(publishStart, publishEnd)
  assert.match(publishDeclaration, /GITHUB_SHA: \$\{\{ github\.sha \}\}[\s\S]*GH_TOKEN: \$\{\{ github\.token \}\}[\s\S]*WEB_BUCKET:/)
  const publish = stepRun('Publish the QA S3 Website only while this commit is current')
  assert.match(publish, /qa-release-freshness\.mjs/)
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-publish-'))
  const tools = join(directory, 'bin')
  const log = join(directory, 'commands.log')
  const frontend = join(repositoryRoot, 'frontend')
  const { server, apiUrl } = startGithubApi(sha)
  try {
    mockTools(tools, log)
    const result = runBash(publish, frontend, baseEnvironment(tools, log, apiUrl))
    assert.equal(result.status, 0, result.stderr)
    assert.match(readFileSync(log, 'utf8'), /aws s3 sync dist s3:\/\/alergoassist-qa-web-123456789012 --delete --only-show-errors/)
  } finally {
    server.kill()
  }

  const staleApi = startGithubApi(newerSha)
  try {
    const staleLog = join(directory, 'stale.log')
    writeFileSync(staleLog, '')
    const result = runBash(publish, frontend, baseEnvironment(tools, staleLog, staleApi.apiUrl))
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /refusing the external operation/)
    assert.equal(readFileSync(staleLog, 'utf8'), '')
  } finally {
    staleApi.server.kill()
  }

  const missingLog = join(directory, 'missing.log')
  writeFileSync(missingLog, '')
  const missing = baseEnvironment(tools, missingLog, apiUrl)
  delete missing.GH_TOKEN
  const missingResult = runBash(publish, frontend, missing)
  assert.notEqual(missingResult.status, 0)
  assert.match(missingResult.stderr, /repository and token are required/)
  assert.equal(readFileSync(missingLog, 'utf8'), '')
})

test('the real smoke block validates S3 reachability, protected 401 and exact CORS', () => {
  const smoke = stepRun('Check the S3 Website and API Gateway after publication')
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-smoke-'))
  const tools = join(directory, 'bin')
  const log = join(directory, 'commands.log')
  const api = startGithubApi(sha)
  try {
    mockTools(tools, log)
    const result = runBash(smoke, repositoryRoot, baseEnvironment(tools, log, api.apiUrl))
    assert.equal(result.status, 0, result.stderr)
  } finally {
    api.server.kill()
  }
})

test('the real record-release block uses guarded GitHub API calls and does not advance a stale baseline', async () => {
  const record = stepRun('Record the fully verified release baseline')
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-record-'))
  const tools = join(directory, 'bin')
  const log = join(directory, 'commands.log')
  mockTools(tools, log)
  const current = startGithubApi(sha)
  try {
    const result = runBash(record, repositoryRoot, baseEnvironment(tools, log, current.apiUrl))
    assert.equal(result.status, 0, result.stderr)
    assert.match(readFileSync(log, 'utf8'), /gh api --method POST repos\/example\/alergoassist\/deployments/)
  } finally {
    current.server.kill()
  }

  const stale = startGithubApi(newerSha)
  try {
    writeFileSync(log, '')
    const result = runBash(record, repositoryRoot, baseEnvironment(tools, log, stale.apiUrl))
    assert.notEqual(result.status, 0)
    assert.match(result.stderr, /refusing the external operation/)
    assert.equal(readFileSync(log, 'utf8'), '')
  } finally {
    stale.server.kill()
  }
})

test('the real publication, smoke and record blocks fail closed on external errors and release the lock by dependency', () => {
  const publish = stepRun('Publish the QA S3 Website only while this commit is current')
  const smoke = stepRun('Check the S3 Website and API Gateway after publication')
  const record = stepRun('Record the fully verified release baseline')
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-failures-'))
  const tools = join(directory, 'bin')
  const log = join(directory, 'commands.log')
  mockTools(tools, log)

  const current = startGithubApi(sha)
  try {
    const base = baseEnvironment(tools, log, current.apiUrl)
    assert.notEqual(runBash(publish, repositoryRoot, { ...base, MOCK_AWS_FAIL: 'true' }).status, 0)
    assert.notEqual(runBash(smoke, repositoryRoot, { ...base, MOCK_CURL_FAIL: 'true' }).status, 0)
    assert.notEqual(runBash(record, repositoryRoot, { ...base, MOCK_GH_FAIL: 'true' }).status, 0)
  } finally {
    current.server.kill()
  }

  assert.match(workflow, /release-qa-operation-lock:\n[\s\S]*if: >-\n\s+always\(\) && needs\.qa-operation-lock\.result == 'success'/)
  assert.match(workflow, /release-qa-operation-lock:\n[\s\S]*needs: \[qa-operation-lock, terraform-preflight-and-deploy, deploy-qa-ecs, publish-web, record-release\]/)
  assert.match(workflow, /record-release:\n[\s\S]*needs\.publish-web\.result == 'success'/)
})
