import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { readWebBundle } from './publish-web.mjs';

const origin = 'https://api.example.test';
const sha = 'a'.repeat(40);

function fixture(t, assetReference = `/releases/${sha}/assets/main.js`) {
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-web-test-'));
  const assets = join(directory, 'assets');
  const index = join(directory, 'index.html');
  const script = join(assets, 'main.js');
  mkdirSync(assets);
  writeFileSync(index, `<script type="module" src="${assetReference}"></script>`);
  writeFileSync(script, `const api = '${origin}'`);
  t.after(() => {
    unlinkSync(index);
    unlinkSync(script);
    rmdirSync(assets);
    rmdirSync(directory);
  });
  return directory;
}

test('stages immutable assets and a cache-free entrypoint under one revision', (t) => {
  const bundle = readWebBundle(sha, fixture(t), origin);
  assert.equal(bundle.prefix, `releases/${sha}`);
  assert.deepEqual(bundle.files.map(file => [file.key, file.cacheControl]), [
    [`${bundle.prefix}/assets/main.js`, 'public, max-age=31536000, immutable'],
    [`${bundle.prefix}/index.html`, 'no-store'],
  ]);
  assert.ok(bundle.files.every(file => Buffer.from(file.checksum, 'base64').length === 32));
});

test('rejects builds that reference a different release or omit the requested API origin', (t) => {
  assert.throws(() => readWebBundle(sha, fixture(t, '/assets/main.js'), origin), /release base path/);
  assert.throws(() => readWebBundle(sha, fixture(t), 'https://other.example.test'), /release base path/);
});
