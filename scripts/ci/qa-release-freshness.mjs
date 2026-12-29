import { spawnSync } from 'node:child_process'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

export class StaleQaReleaseError extends Error {
  constructor() {
    super('QA advanced beyond this run; refusing the external operation.')
    this.name = 'StaleQaReleaseError'
  }
}

export function assertCurrentQaHead(expectedSha, actualSha) {
  if (!/^[a-f0-9]{40}$/.test(expectedSha ?? '') || !/^[a-f0-9]{40}$/.test(actualSha ?? '')) {
    throw new Error('Expected and current QA commits must be full Git SHAs.')
  }
  if (expectedSha !== actualSha) throw new StaleQaReleaseError()
}

export async function runGuardedOperation(expectedSha, getCurrentSha, operation) {
  const actualSha = await getCurrentSha()
  assertCurrentQaHead(expectedSha, actualSha)
  return operation()
}

async function getCurrentQaHead() {
  const repository = process.env.GITHUB_REPOSITORY
  const token = process.env.GH_TOKEN || process.env.GITHUB_TOKEN
  if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repository ?? '') || !token) {
    throw new Error('GitHub repository and token are required for the QA freshness check.')
  }

  const apiBase = (process.env.GITHUB_API_URL || 'https://api.github.com').replace(/\/$/, '')
  const response = await fetch(`${apiBase}/repos/${repository}/branches/qa`, {
    headers: {
      Accept: 'application/vnd.github+json',
      Authorization: `Bearer ${token}`,
      'X-GitHub-Api-Version': '2022-11-28',
    },
    signal: AbortSignal.timeout(10_000),
  })
  if (!response.ok) throw new Error(`GitHub QA freshness check failed with HTTP ${response.status}.`)
  const branch = await response.json()
  return branch.commit?.sha
}

async function main() {
  const separator = process.argv.indexOf('--')
  if (separator < 0 || separator === process.argv.length - 1) {
    throw new Error('Usage: qa-release-freshness.mjs [--capture] -- <command> [args...]')
  }
  const capture = process.argv[2] === '--capture'
  const expectedSha = process.env.GITHUB_SHA

  await runGuardedOperation(expectedSha, getCurrentQaHead, () => {
    const result = spawnSync(process.argv[separator + 1], process.argv.slice(separator + 2), {
      encoding: 'utf8',
      stdio: capture ? ['inherit', 'pipe', 'inherit'] : 'inherit',
      windowsHide: true,
    })
    if (result.error) throw new Error(`Could not start the guarded command: ${result.error.message}`)
    if (capture && result.stdout) process.stdout.write(result.stdout)
    if (result.status !== 0) process.exitCode = result.status ?? 1
  })
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main().catch((error) => {
    process.stderr.write(`${error.message}\n`)
    process.exitCode = 1
  })
}
