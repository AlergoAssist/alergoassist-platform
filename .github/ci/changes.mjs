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
  const pipelinePath = path => /^\.github\/(ci|workflows|actions)\//.test(path) || path === '.gitleaks.toml';
  const shared = applicationPaths.some(path =>
    pipelinePath(path) ||
    (path.startsWith('backend/') && !path.startsWith('backend/services/')) ||
    /^backend\/services\/[^/]+\/pom\.xml$/.test(path) ||
    ['compose.yaml', 'compose.services.yaml'].includes(path));
  const identityFixture = applicationPaths.some(path =>
    path.startsWith('tests/functional/identity/') || path.startsWith('scripts/testing/'));

  return {
    include: services.filter(service => shared ||
      (identityFixture && service.newman) ||
      applicationPaths.some(path => path.startsWith(`backend/services/${service.module}/`) ||
        (service.newman && path.startsWith(`tests/functional/${service.newman}/`)))),
    terraform: applicationPaths.some(path => path.startsWith('infrastructure/terraform/') || pipelinePath(path)),
  };
}

function git(...args) {
  const result = spawnSync('git', args, { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  return result.status === 0 ? result.stdout : undefined;
}

export function detect(eventName, event, head) {
  if (eventName === 'workflow_dispatch') {
    if (event.inputs?.qa_operation && event.inputs.qa_operation !== 'none') {
      if (event.inputs.publish === 'true' || event.inputs.publish === true) throw new Error('Run publication and promotion separately.');
      return { include: [], terraform: true, verifiedPush: false };
    }
    return { include: selectServices(event.inputs?.services ?? 'all'), terraform: true, verifiedPush: false };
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
    console.warn('Change comparison unavailable. Validating all services and Terraform.');
    return { include: services, terraform: true, verifiedPush: false };
  }
  return { ...classify(changed.split('\0').filter(Boolean)), verifiedPush: push && hasBase };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const event = JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, 'utf8'));
  const { include, terraform, verifiedPush } = detect(process.env.GITHUB_EVENT_NAME, event, process.env.GITHUB_SHA);
  console.log(`Selected services: ${include.map(service => service.name).join(', ') || 'none'}. Terraform: ${terraform}.`);
  appendFileSync(process.env.GITHUB_OUTPUT, [
    `matrix=${JSON.stringify({ include })}`,
    `has_services=${include.length > 0}`,
    `terraform=${terraform}`,
    `verified_push=${verifiedPush}`,
    '',
  ].join('\n'));
}
