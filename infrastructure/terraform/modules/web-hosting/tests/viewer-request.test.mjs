import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const template = readFileSync(new URL('../viewer-request.js.tftpl', import.meta.url), 'utf8');
const hostname = 'web.example.test';
const active = 'a'.repeat(40);
const previous = 'b'.repeat(40);

function request(uri, { host = hostname, release = active, defaultDomain = false } = {}) {
  const code = template
    .replace('${jsonencode(hostname)}', JSON.stringify(defaultDomain ? '' : hostname))
    .replace('${jsonencode(release)}', JSON.stringify(release));
  const handler = runInNewContext(code + '\nhandler');
  return handler({ request: { headers: { host: { value: host } }, uri } });
}

test('rewrites only known SPA navigation to the active release HTML', () => {
  for (const uri of ['/', '/iniciar-sesion', '/mi-cuenta', '/usuarios/', '/pacientes/12345678-1234-1234-1234-123456789abc']) {
    assert.equal(request(uri).uri, `/releases/${active}/index.html`);
  }
});

test('keeps immutable assets for current and previous releases', () => {
  const currentAsset = `/releases/${active}/assets/index-Qe24k5.js`;
  const previousAsset = `/releases/${previous}/assets/card-q_i7cc1.css`;
  assert.equal(request(currentAsset).uri, currentAsset);
  assert.equal(request(previousAsset).uri, previousAsset);
});

test('rejects direct host, unpublished state, and non-SPA origin paths', () => {
  assert.equal(request('/', { host: 'd123.cloudfront.net' }).statusCode, 403);
  assert.equal(request('/', { release: '' }).statusCode, 403);
  for (const uri of ['/api/v1/auth/me', '/internal/v1/users', '/actuator/health', '/assets/missing.js',
    `/releases/${active}/index.html`, `/releases/${active}/manifest.json`, '/pacientes/no-es-un-id']) {
    assert.equal(request(uri).statusCode, 404);
  }
});

test('accepts the generated CloudFront hostname for the default-certificate mode', () => {
  assert.equal(request('/', { host: 'd123example.cloudfront.net', defaultDomain: true }).uri,
    `/releases/${active}/index.html`);
  assert.equal(request('/', { host: 'web.example.test', defaultDomain: true }).statusCode, 403);
});
