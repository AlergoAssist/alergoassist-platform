import test from 'node:test'
import assert from 'node:assert/strict'
import { assertReleaseTreeCompatible } from './release-tree-compatibility.mjs'

test('Release Please metadata does not invalidate an otherwise identical QA baseline', () => {
  assert.doesNotThrow(() => assertReleaseTreeCompatible([
    'diff --git a/CHANGELOG.md b/CHANGELOG.md',
    '+# v0.2.0',
    'diff --git a/.release-please-manifest.json b/.release-please-manifest.json',
    '+  ".": "0.2.0"',
    'diff --git a/package.json b/package.json',
    '-  "version": "0.1.0",',
    '+  "version": "0.2.0",',
    'diff --git a/package-lock.json b/package-lock.json',
    '-    "version": "0.1.0",',
    '+    "version": "0.2.0",',
  ].join('\n')))
})

test('application or infrastructure changes invalidate the QA baseline match', () => {
  assert.throws(
    () => assertReleaseTreeCompatible('diff --git a/backend/services/identity-service/src/main.java b/backend/services/identity-service/src/main.java\n+changed'),
    /outside Release Please metadata/,
  )
})

test('dependency changes inside package metadata are rejected', () => {
  assert.throws(
    () => assertReleaseTreeCompatible('diff --git a/package.json b/package.json\n+  "dependencies": {}'),
    /non-version metadata/,
  )
})
