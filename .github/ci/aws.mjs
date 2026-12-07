import { spawnSync } from 'node:child_process';

export const qa = '533267218013';
export const sharedRegistry = '763348635102.dkr.ecr.us-east-1.amazonaws.com';
export const isSha = value => /^[a-f0-9]{40}$/.test(value);
export const isDigest = value => /^sha256:[a-f0-9]{64}$/.test(value);
export const isBucket = value => /^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(value);
export const releaseKey = (sha, service) => `releases/${sha}/${service}`;
export const repository = service => `alergoassist/${service.module}`;

export function run(executable, args, { label = `${executable} ${args.slice(0, 2).join(' ')}`, input, allowed = [0], env } = {}) {
  const result = spawnSync(executable, args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, input, env });
  if (!allowed.includes(result.status)) {
    throw new Error(`${label} failed (exit ${result.status ?? 'unavailable'}).`);
  }
  return result.stdout;
}

export function aws(group, operation, ...args) {
  const output = run('aws', [group, operation, ...args, '--region', 'us-east-1', '--output', 'json',
    '--no-cli-pager', '--no-cli-auto-prompt', '--cli-connect-timeout', '5', '--cli-read-timeout', '30']);
  return output.trim() ? JSON.parse(output) : {};
}
