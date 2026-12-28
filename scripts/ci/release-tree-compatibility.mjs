import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

export const releaseOnlyFiles = new Set([
  'CHANGELOG.md',
  '.release-please-manifest.json',
  'package.json',
  'package-lock.json',
])

export function assertReleaseTreeCompatible(diffText) {
  let currentFile = null
  const unexpected = []
  for (const line of diffText.split(/\r?\n/)) {
    if (line.startsWith('diff --git ')) {
      currentFile = line.match(/^diff --git a\/(.+) b\/(.+)$/)?.[2] ?? null
      continue
    }
    if (!currentFile || !line.startsWith('+') && !line.startsWith('-') || line.startsWith('+++') || line.startsWith('---')) continue
    if (!releaseOnlyFiles.has(currentFile)) {
      unexpected.push(currentFile)
      continue
    }
    if ((currentFile === 'package.json' || currentFile === 'package-lock.json') &&
        !/^[-+]\s*"version"\s*:/.test(line)) {
      unexpected.push(`${currentFile} (non-version metadata)`)
    }
  }
  if (unexpected.length > 0) {
    throw new Error(`QA and release trees differ outside Release Please metadata: ${[...new Set(unexpected)].join(', ')}`)
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  assertReleaseTreeCompatible(readFileSync(0, 'utf8'))
}
