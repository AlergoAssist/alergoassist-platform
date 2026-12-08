import { spawnSync } from 'node:child_process';
import { appendFileSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

export const services = JSON.parse(readFileSync(new URL('./services.json', import.meta.url)));

export function selectServices(input) {
  if (input === 'all') return services;
  if (input === 'none') return [];
  const names = input.split(',').map(name => name.trim());
  if (new Set(names).size !== names.length || names.some(name => !services.some(service => service.name === name))) {
    throw new Error('Select all, none, or a comma-separated list of unique service names.');
  }
  return services.filter(service => names.includes(service.name));
}

export function classify(paths) {
  const applicationPaths = paths.filter(path => !/\.(md|adoc|rst)$/i.test(path) && !path.startsWith('docs/'));
  const pagesPath = path => /^\.github\/ci\/pages(?:\.test)?\.mjs$/.test(path);
  const pipelinePath = path => !pagesPath(path) && (/^\.github\/(ci|workflows|actions)\//.test(path) || path === '.gitleaks.toml');
  const sharedRuntime = applicationPaths.some(path =>
    (path.startsWith('backend/') && !path.startsWith('backend/services/')) ||
    /^backend\/services\/[^/]+\/pom\.xml$/.test(path) ||
    ['compose.yaml', 'compose.services.yaml'].includes(path));
  const identityFixture = applicationPaths.some(path =>
    path.startsWith('tests/functional/identity/') || path.startsWith('scripts/testing/'));
  const pipelineChanged = applicationPaths.some(pipelinePath);
  const servicePath = (path, service) => path.startsWith(`backend/services/${service.module}/`);
  const affected = services.filter(service => sharedRuntime ||
    applicationPaths.some(path => servicePath(path, service) && !path.includes('/src/test/')));
  const webAffected = applicationPaths.some(path => (path.startsWith('frontend/') &&
    !path.startsWith('frontend/tests/') && !/\.(test|spec)\.[^.]+$/.test(path)) ||
    path === '.github/ci/pages.mjs');

  return {
    include: services.filter(service => pipelineChanged || sharedRuntime || applicationPaths.some(path => servicePath(path, service)) ||
      (identityFixture && service.newman) ||
      (service.newman && applicationPaths.some(path => path.startsWith(`tests/functional/${service.newman}/`)))),
    affected,
    frontend: webAffected || applicationPaths.some(path => path.startsWith('frontend/') || pagesPath(path) || path === '.github/workflows/ci.yml'),
    webAffected,
    terraform: pipelineChanged || applicationPaths.some(path => path.startsWith('infrastructure/terraform/')),
  };
}

function git(...args) {
  const result = spawnSync('git', args, { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  return result.status === 0 ? result.stdout : undefined;
}

export function detect(eventName, event, head) {
  if (eventName === 'workflow_dispatch') {
    if (event.inputs?.qa_operation && event.inputs.qa_operation !== 'none') {
      if ([event.inputs.publish, event.inputs.publish_web].some(value => value === 'true' || value === true)) {
        throw new Error('Run publication and promotion separately.');
      }
      return { include: [], affected: [], frontend: false, webAffected: false, terraform: true, verifiedPush: false };
    }
    const include = selectServices(event.inputs?.services ?? 'all');
    const webAffected = ['true', true].includes(event.inputs?.publish_web);
    const frontend = webAffected || ['true', true].includes(event.inputs?.frontend);
    return { include, affected: include, frontend, webAffected, terraform: !frontend || include.length > 0, verifiedPush: false };
  }
  if (!['push', 'pull_request', 'pull_request_review'].includes(eventName)) throw new Error('Unsupported change event.');

  const push = eventName === 'push';
  const base = push ? event.before : event.pull_request?.base.sha;
  const hasBase = /^[0-9a-f]{40}$/.test(base ?? '') && !/^0+$/.test(base) && git('cat-file', '-e', `${base}^{commit}`) !== undefined;
  const forkPoint = !hasBase && push && event.created && event.ref !== 'refs/heads/qa'
    ? git('merge-base', head, 'refs/remotes/origin/qa')?.trim()
    : undefined;
  const comparison = hasBase ? base : forkPoint;
  const changed = comparison === undefined ? undefined : git('diff', '--name-only', '-z', '--no-renames', comparison, head, '--');
  if (changed === undefined) {
    console.warn('Change comparison unavailable. Validating all services, frontend and Terraform.');
    return { include: services, affected: [], frontend: true, webAffected: false, terraform: true, verifiedPush: false };
  }
  return { ...classify(changed.split('\0').filter(Boolean)), verifiedPush: push && hasBase };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const event = JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, 'utf8'));
  const { include, affected, frontend, webAffected, terraform, verifiedPush } = detect(process.env.GITHUB_EVENT_NAME, event, process.env.GITHUB_SHA);
  console.log(`Selected services: ${include.map(service => service.name).join(', ') || 'none'}. Frontend: ${frontend}. Terraform: ${terraform}.`);
  appendFileSync(process.env.GITHUB_OUTPUT, [
    `matrix=${JSON.stringify({ include })}`,
    `has_services=${include.length > 0}`,
    `release_matrix=${JSON.stringify({ include: affected })}`,
    `release_services=${affected.map(service => service.name).join(',')}`,
    `frontend=${frontend}`,
    `web_affected=${webAffected}`,
    `terraform=${terraform}`,
    `verified_push=${verifiedPush}`,
    '',
  ].join('\n'));
}
