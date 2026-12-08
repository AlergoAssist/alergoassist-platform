import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { githubApi } from './github.mjs';

const hostname = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,62}$/;
const shaPattern = /^[0-9a-f]{40}$/;
const deploymentPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

export function pagesConfig(env) {
  const { PAGES_WEB_ORIGIN: web, VITE_WEB_API_ORIGIN: api, PAGES_SITE_DOMAIN: site,
    PAGES_BRANCH: branch, RELEASE_SHA: sha, PAGES_PROJECT: project, PAGES_MODE: mode = 'custom' } = env;
  if (mode === 'preview') {
    if (branch !== 'qa' || !validProject(project) || api || !shaPattern.test(sha ?? '') || web !== `https://${project}.pages.dev`) {
      throw new Error('The provisional release requires the QA project pages.dev origin, a full SHA and no API origin.');
    }
    return { web, api: '', branch, sha, mode };
  }
  const childHost = origin => {
    const host = origin?.slice(8);
    return origin?.startsWith('https://') && hostname.test(host) && host.endsWith(`.${site}`) &&
      !host.slice(0, -(site.length + 1)).includes('.');
  };
  if (mode !== 'custom' || !hostname.test(site ?? '') || site === 'pages.dev' || site.endsWith('.pages.dev') ||
      !childHost(web) || !childHost(api) || web === api || !['qa', 'main'].includes(branch) || !shaPattern.test(sha ?? '')) {
    throw new Error('Set the approved site domain, two distinct HTTPS hostnames, production branch and full release SHA.');
  }
  return { web, api, branch, sha, mode };
}

const validProject = name => /^[a-z0-9][a-z0-9-]{0,57}$/.test(name ?? '');
const connectionSource = config => config.mode === 'preview' ? "'none'" : config.api;

function release({ sha, web, api }) {
  return { sha, web, api };
}

function matchesRelease(record, config) {
  return Object.entries(release(config)).every(([key, value]) => record?.[key] === value);
}

export function preparePages(directory, config) {
  if (!existsSync(join(directory, 'index.html')) ||
      ['404.html', '_worker.js', '_redirects', '_headers'].some(file => existsSync(join(directory, file)))) {
    throw new Error('Expected a fresh, static Vite SPA build with the default Pages routing.');
  }
  const preview = readFileSync(join(directory, 'index.html'), 'utf8').includes('name="alergoassist-pages-preview"');
  if (preview !== (config.mode === 'preview')) throw new Error('The Vite build mode does not match the Pages delivery mode.');
  writeFileSync(join(directory, '_headers'), `/*
  Content-Security-Policy: default-src 'self'; connect-src ${connectionSource(config)}; base-uri 'none'; frame-ancestors 'none'; object-src 'none'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; form-action ${config.mode === 'preview' ? "'none'" : "'self'"}
  X-Content-Type-Options: nosniff
  Referrer-Policy: no-referrer
  Strict-Transport-Security: max-age=31536000
  X-Robots-Tag: noindex
/assets/*
  Cache-Control: public, max-age=31536000, immutable
/release.json
  Cache-Control: no-store
`);
  writeFileSync(join(directory, 'release.json'), `${JSON.stringify(release(config))}\n`);
}

export function verifyPagesProject(project, config) {
  const host = new URL(config.web).hostname;
  const matchesHost = config.mode === 'preview'
    ? project?.subdomain === host && Array.isArray(project.domains) && project.domains.every(domain => domain === host)
    : project?.domains?.includes(host);
  if (project?.production_branch !== config.branch || project.source || !matchesHost) {
    throw new Error('The Pages project needs Direct Upload, the expected production branch and the approved custom hostname.');
  }
}

function request(fetcher, url, options) {
  return fetcher(url, { ...options, redirect: 'manual', signal: AbortSignal.timeout(12_000) });
}

const splitHeader = (response, name) => response.headers.get(name)?.toLowerCase().split(/\s*,\s*/) ?? [];

export async function smokeApi(config, fetcher = fetch) {
  if (config.mode === 'preview') return;
  const login = `${config.api}/api/v1/auth/login`;
  const preflight = origin => request(fetcher, login, { method: 'OPTIONS', headers: {
    Origin: origin,
    'Access-Control-Request-Method': 'POST',
    'Access-Control-Request-Headers': 'content-type,x-csrf-token',
  } });
  const [allowed, denied, anonymous] = await Promise.all([
    preflight(config.web), preflight('https://pages-smoke.invalid'),
    request(fetcher, `${config.api}/api/v1/auth/me`, { headers: { Origin: config.web } }),
  ]);
  if (!allowed.ok || allowed.headers.get('access-control-allow-origin') !== config.web ||
      allowed.headers.get('access-control-allow-credentials') !== 'true' ||
      !splitHeader(allowed, 'access-control-allow-methods').includes('post') ||
      !['content-type', 'x-csrf-token'].every(name => splitHeader(allowed, 'access-control-allow-headers').includes(name)) ||
      denied.headers.has('access-control-allow-origin') || anonymous.status !== 401) {
    throw new Error('API smoke failed for credentialed CORS, rejected foreign origin or anonymous profile access.');
  }
}

export async function smokePages(config, fetcher = fetch) {
  const [root, deep, version] = await Promise.all([
    request(fetcher, `${config.web}/`),
    request(fetcher, `${config.web}/iniciar-sesion`),
    request(fetcher, `${config.web}/release.json?sha=${config.sha}`),
  ]);
  for (const document of [root, deep]) {
    if (!document.ok || !document.headers.get('content-type')?.includes('text/html') ||
        document.headers.get('x-content-type-options') !== 'nosniff' ||
        !document.headers.get('content-security-policy')?.includes(`connect-src ${connectionSource(config)};`)) {
      throw new Error('Pages smoke failed for the SPA, deep links or security headers.');
    }
    const html = await document.text();
    if (!html.includes('id="root"') || (config.mode === 'preview') !== html.includes('name="alergoassist-pages-preview"')) {
      throw new Error('Pages served an unexpected SPA document.');
    }
  }
  if (!version.ok || !version.headers.get('content-type')?.includes('application/json') ||
      !splitHeader(version, 'cache-control').includes('no-store') || !matchesRelease(await version.json(), config)) {
    throw new Error('The public Pages release does not match the requested SHA and origins.');
  }
}

function cloudflare(env) {
  const { CLOUDFLARE_ACCOUNT_ID: account, CLOUDFLARE_API_TOKEN: token, PAGES_PROJECT: project } = env;
  if (!/^[a-f0-9]{32}$/.test(account ?? '') || !validProject(project) || !token) {
    throw new Error('Set the approved Cloudflare account, Direct Upload project and Pages token.');
  }
  const base = `https://api.cloudflare.com/client/v4/accounts/${account}/pages/projects/${project}`;
  return async (path = '', method = 'GET') => {
    const response = await request(fetch, `${base}${path}`, { method, headers: { Authorization: `Bearer ${token}` } });
    if (!response.ok) throw new Error(`Cloudflare Pages API failed (HTTP ${response.status}).`);
    const result = await response.json();
    if (!result.success || !result.result) throw new Error('Cloudflare Pages did not confirm the operation.');
    return result.result;
  };
}

function productionDeployment(deployment, config) {
  return deploymentPattern.test(deployment?.id ?? '') && deployment.environment === 'production' &&
    deployment.deployment_trigger?.metadata?.branch === config.branch &&
    deployment.deployment_trigger.metadata.commit_hash === config.sha;
}

async function verifyLive(api, config) {
  for (let attempt = 1; attempt <= 6; attempt++) {
    try {
      const project = await api();
      if (!productionDeployment(project.canonical_deployment, config)) throw new Error('Pages has not activated the requested production SHA.');
      await smokePages(config);
      console.log(`Pages verified ${config.sha}, deployment ${project.canonical_deployment.id}.`);
      return;
    } catch (error) {
      if (attempt === 6) throw error;
      await new Promise(resolve => setTimeout(resolve, 5_000));
    }
  }
}

async function main(command, arg, env) {
  const config = pagesConfig(env);
  if (command === 'prepare') return preparePages(arg ?? 'frontend/dist', config);
  const api = cloudflare(env);
  const project = await api();
  verifyPagesProject(project, config);
  if (command === 'preflight') {
    if (env.GITHUB_ACTIONS === 'true') {
      const ref = await githubApi(env)(`git/ref/heads/${config.branch}`);
      if (ref.object?.sha !== config.sha) throw new Error('A newer head is on the delivery branch. Publish the current revision.');
    }
    const record = JSON.parse(readFileSync(join(arg ?? 'frontend/dist', 'release.json'), 'utf8'));
    if (!matchesRelease(record, config)) throw new Error('Release artifact does not match the approved Pages target.');
    if (config.mode === 'custom') {
      const { status } = await api(`/domains/${new URL(config.web).hostname}`);
      if (status !== 'active') throw new Error('Activate the Pages custom domain and its TLS certificate before publishing.');
    }
    await smokeApi(config);
    console.log(`Pages ${config.mode} preflight passed. Previous deployment: ${project.canonical_deployment?.id ?? 'none'}.`);
  } else if (command === 'smoke') {
    await verifyLive(api, config);
    await smokeApi(config);
  } else if (command === 'rollback' && deploymentPattern.test(arg ?? '')) {
    const earlier = await api(`/deployments/${arg}`);
    if (!productionDeployment(earlier, config)) throw new Error('Choose the deployment ID for the requested production SHA.');
    await smokeApi(config);
    await api(`/deployments/${arg}/rollback`, 'POST');
    await verifyLive(api, config);
  } else {
    throw new Error('Use prepare, preflight, smoke or rollback with an approved production deployment ID.');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    await main(process.argv[2], process.argv[3], process.env);
  } catch (error) {
    console.error(error instanceof SyntaxError ? 'Invalid Pages release metadata.' : error.message);
    process.exitCode = 1;
  }
}
