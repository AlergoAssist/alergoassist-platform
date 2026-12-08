import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { pagesConfig, preparePages, smokeApi, smokePages, verifyPagesProject } from './pages.mjs';

const environment = {
  PAGES_SITE_DOMAIN: 'example.test', PAGES_WEB_ORIGIN: 'https://web.example.test',
  VITE_WEB_API_ORIGIN: 'https://api.example.test', PAGES_BRANCH: 'qa', RELEASE_SHA: 'a'.repeat(40),
};
const config = pagesConfig(environment);
const previewEnvironment = { ...environment, PAGES_MODE: 'preview', PAGES_PROJECT: 'qa-preview',
  PAGES_WEB_ORIGIN: 'https://qa-preview.pages.dev', VITE_WEB_API_ORIGIN: '' };

test('Pages requires distinct sibling HTTPS origins and an approved branch and SHA', () => {
  assert.equal(config.web, environment.PAGES_WEB_ORIGIN);
  assert.equal(pagesConfig({ ...environment, PAGES_BRANCH: 'main' }).branch, 'main');
  for (const invalid of [
    { PAGES_WEB_ORIGIN: 'https://web.pages.dev' }, { PAGES_WEB_ORIGIN: 'https://sub.web.example.test' },
    { PAGES_WEB_ORIGIN: 'https://web.example.test/' }, { PAGES_WEB_ORIGIN: 'http://web.example.test' },
    { PAGES_WEB_ORIGIN: environment.VITE_WEB_API_ORIGIN }, { PAGES_BRANCH: 'feature' }, { RELEASE_SHA: 'abc' },
    { PAGES_SITE_DOMAIN: 'pages.dev', PAGES_WEB_ORIGIN: 'https://web.pages.dev', VITE_WEB_API_ORIGIN: 'https://api.pages.dev' },
  ]) assert.throws(() => pagesConfig({ ...environment, ...invalid }), /approved site domain/);
});

test('static release adds headers and SHA while preserving built files and automatic SPA routing', t => {
  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-pages-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  writeFileSync(join(directory, 'index.html'), '<div id="root"></div>');
  preparePages(directory, config);
  assert.deepEqual(JSON.parse(readFileSync(join(directory, 'release.json'), 'utf8')), {
    sha: config.sha, web: config.web, api: config.api,
  });
  assert.match(readFileSync(join(directory, '_headers'), 'utf8'), /connect-src https:\/\/api\.example\.test;/);
  assert.equal(readFileSync(join(directory, 'index.html'), 'utf8'), '<div id="root"></div>');
  assert.throws(() => preparePages(directory, config), /fresh, static/);
});

test('preflight rejects the wrong project branch, Git integration and missing hostname', () => {
  const project = { production_branch: 'qa', domains: ['web.example.test'] };
  assert.doesNotThrow(() => verifyPagesProject(project, config));
  for (const invalid of [{ production_branch: 'main' }, { domains: ['dev.pages.dev'] }, { source: { type: 'github' } }]) {
    assert.throws(() => verifyPagesProject({ ...project, ...invalid }, config), /Direct Upload/);
  }
});

test('provisional Pages stays isolated from the API, PROD and projects with custom domains', async t => {
  const preview = pagesConfig(previewEnvironment);
  const domain = 'qa-preview.pages.dev';
  const project = { production_branch: 'qa', subdomain: domain, domains: [domain] };
  assert.doesNotThrow(() => verifyPagesProject(project, preview));
  assert.throws(() => verifyPagesProject({ ...project, domains: [domain, 'web.example.test'] }, preview), /custom hostname/);
  assert.throws(() => pagesConfig({ ...previewEnvironment, PAGES_BRANCH: 'main' }), /provisional release/);
  assert.throws(() => pagesConfig({ ...previewEnvironment, VITE_WEB_API_ORIGIN: environment.VITE_WEB_API_ORIGIN }), /provisional release/);
  await smokeApi(preview, () => assert.fail('The preview must not call AWS.'));

  const directory = mkdtempSync(join(tmpdir(), 'alergoassist-pages-preview-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const index = join(directory, 'index.html');
  writeFileSync(index, '<div id="root"></div>');
  assert.throws(() => preparePages(directory, preview), /build mode/);
  writeFileSync(index, '<meta name="alergoassist-pages-preview" content="true"><div id="root"></div>');
  assert.throws(() => preparePages(directory, config), /build mode/);
  preparePages(directory, preview);
  assert.match(readFileSync(join(directory, '_headers'), 'utf8'), /connect-src 'none';.*form-action 'none'/);
});

test('API smoke detects unsafe CORS and unauthenticated profile access without submitting login', async () => {
  const fetcher = (allowForeign, profileStatus) => (url, { method, headers, redirect }) => {
    assert.equal(redirect, 'manual');
    if (url.endsWith('/me')) return new Response(null, { status: profileStatus });
    assert.equal(method, 'OPTIONS');
    const allowed = headers.Origin === config.web || allowForeign;
    return new Response(null, { status: 204, headers: allowed ? {
      'Access-Control-Allow-Origin': headers.Origin, 'Access-Control-Allow-Credentials': 'true',
      'Access-Control-Allow-Methods': 'GET, POST', 'Access-Control-Allow-Headers': 'Content-Type, X-CSRF-Token',
    } : {} });
  };
  await smokeApi(config, fetcher(false, 401));
  await assert.rejects(smokeApi(config, fetcher(true, 401)), /API smoke failed/);
  await assert.rejects(smokeApi(config, fetcher(false, 200)), /API smoke failed/);
});

test('Pages smoke detects incorrect SHA, missing SPA fallback and missing security headers', async () => {
  const fetcher = (sha, fallback, csp) => url => url.includes('/release.json')
    ? Response.json({ sha, web: config.web, api: config.api }, { headers: { 'Cache-Control': 'no-store' } })
    : new Response('<div id="root"></div>', {
      status: fallback || !url.endsWith('/iniciar-sesion') ? 200 : 404,
      headers: { 'content-type': 'text/html', 'x-content-type-options': 'nosniff', 'content-security-policy': csp },
    });
  const csp = `connect-src ${config.api};`;
  await smokePages(config, fetcher(config.sha, true, csp));
  await assert.rejects(smokePages(config, fetcher('b'.repeat(40), true, csp)), /requested SHA/);
  await assert.rejects(smokePages(config, fetcher(config.sha, false, csp)), /SPA/);
  await assert.rejects(smokePages(config, fetcher(config.sha, true, '')), /security headers/);
});
