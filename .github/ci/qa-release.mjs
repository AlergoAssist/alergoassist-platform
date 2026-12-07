import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { selectServices, services } from './changes.mjs';
import { aws, isBucket, isDigest, isSha, qa, releaseKey, repository, run, sharedRegistry } from './aws.mjs';
import { managedChanges, reviewRollout } from './qa-plan.mjs';

const cluster = 'alergoassist-qa';
const root = 'infrastructure/terraform/environments/qa';

function batches(values, size) {
  return Array.from({ length: Math.ceil(values.length / size) }, (_, index) => values.slice(index * size, (index + 1) * size));
}

function liveServices(entries) {
  const names = entries.map(service => service.name);
  const all = batches(names, 10).flatMap(group => {
    const result = aws('ecs', 'describe-services', '--cluster', cluster, '--services', ...group);
    if (result.failures?.length || result.services?.length !== group.length) throw new Error('The expected QA ECS services were not found.');
    return result.services;
  });
  return Object.fromEntries(entries.map(entry => {
    const service = all.find(candidate => candidate.serviceName === entry.name);
    const [deployment] = service?.deployments ?? [];
    if (service?.status !== 'ACTIVE' || service.desiredCount < 1 || service.pendingCount !== 0 ||
        service.runningCount !== service.desiredCount || service.deployments.length !== 1 ||
        deployment?.status !== 'PRIMARY' || deployment.rolloutState !== 'COMPLETED' ||
        deployment.taskDefinition !== service.taskDefinition) {
      throw new Error(`QA service ${entry.name} must be active, running and stable.`);
    }
    const { taskDefinition } = aws('ecs', 'describe-task-definition', '--task-definition', service.taskDefinition);
    const image = taskDefinition.containerDefinitions.find(container => container.name === entry.name)?.image;
    if (!image?.startsWith(`${sharedRegistry}/${repository(entry)}@`) || !isDigest(image.split('@')[1]) ||
        image !== taskDefinition.containerDefinitions.find(container => container.name === 'prepare-scratch')?.image) {
      throw new Error(`Expected a pinned workload and scratch image for ${entry.name}.`);
    }
    return [entry.name, { service, image }];
  }));
}

function releaseImage(sha, entry, bucket, directory) {
  const prefix = releaseKey(sha, entry.name);
  const path = join(directory, `${entry.name}-release.json`);
  const args = ['--bucket', bucket, '--expected-bucket-owner', qa];
  aws('s3api', 'get-object', ...args, '--key', `${prefix}/release.json`, '--checksum-mode', 'ENABLED', path);
  const record = JSON.parse(readFileSync(path, 'utf8'));
  if (record.sha !== sha || record.service !== entry.name || record.jarKey !== `${prefix}/service.jar` ||
      !record.image?.startsWith(`${sharedRegistry}/${repository(entry)}@`) || !isDigest(record.image.split('@')[1]) ||
      !/^[A-Za-z0-9+/]{43}=$/.test(record.jarSha256)) {
    throw new Error(`Invalid release record for ${entry.name}.`);
  }
  const jar = aws('s3api', 'head-object', ...args, '--key', record.jarKey, '--checksum-mode', 'ENABLED');
  if (jar.ChecksumSHA256 !== record.jarSha256 || jar.ServerSideEncryption !== 'AES256') {
    throw new Error(`The published JAR does not match the release record for ${entry.name}.`);
  }
  return record.image;
}

function verifyHealth(entries, rollout, previous) {
  const changed = entries.filter(entry => rollout[entry.name].before !== rollout[entry.name].after);
  for (const group of batches(changed, 10)) {
    aws('ecs', 'wait', 'services-stable', '--cluster', cluster, '--services', ...group.map(entry => entry.name));
  }
  const current = liveServices(services);
  for (const entry of services) {
    const name = entry.name;
    const { service, image } = current[name];
    const expected = rollout[name]?.after ?? previous[name].image;
    if (image !== expected || (!rollout[name] && previous[name].service.taskDefinition !== service.taskDefinition)) {
      throw new Error(`Unexpected revision or digest for ${name}. Check for an ECS rollback or a concurrent update.`);
    }
    if (!changed.includes(entry)) continue;
    const { taskArns } = aws('ecs', 'list-tasks', '--cluster', cluster, '--service-name', name, '--desired-status', 'RUNNING');
    if (taskArns?.length !== service.desiredCount) throw new Error(`Unexpected running task count for ${name}.`);
    const tasks = batches(taskArns, 100).flatMap(group => aws('ecs', 'describe-tasks', '--cluster', cluster, '--tasks', ...group).tasks ?? []);
    if (tasks.length !== taskArns.length) throw new Error(`Unable to verify the running tasks for ${name}.`);
    for (const task of tasks) {
      const app = task.containers.find(container => container.name === name);
      if (task.taskDefinitionArn !== service.taskDefinition || task.lastStatus !== 'RUNNING' ||
          task.healthStatus !== 'HEALTHY' || app?.healthStatus !== 'HEALTHY' || app.imageDigest !== image.split('@')[1]) {
        throw new Error(`A new task for ${name} failed the application health or digest check.`);
      }
    }
    for (const group of service.loadBalancers) {
      const targets = tasks.map(task => {
        const ip = task.attachments.flatMap(attachment => attachment.details)
          .find(detail => detail.name === 'privateIPv4Address')?.value;
        if (!ip) throw new Error(`The task ENI for ${name} has no private IP.`);
        return `Id=${ip},Port=${group.containerPort}`;
      });
      aws('elbv2', 'wait', 'target-in-service', '--target-group-arn', group.targetGroupArn, '--targets', ...targets);
    }
    console.log(`${name}: completed rollout, ${tasks.length} healthy tasks, ${service.loadBalancers.length} healthy target groups.`);
  }
}

function release(directory) {
  const operation = process.env.OPERATION;
  const infrastructure = operation === 'infrastructure-plan';
  const apply = operation === 'apply';
  const sha = process.env.RELEASE_SHA;
  const bucket = process.env.QA_ARTIFACT_BUCKET;
  const stateBucket = process.env.QA_TF_STATE_BUCKET;
  const stateKey = process.env.QA_TF_STATE_KEY;
  if (!['plan', 'apply', 'infrastructure-plan'].includes(operation) ||
      (apply && !/^[a-f0-9]{64}$/.test(process.env.REVIEWED_PLAN)) ||
      process.env.GITHUB_EVENT_NAME !== 'workflow_dispatch' || process.env.GITHUB_REF !== 'refs/heads/qa' ||
      !isSha(process.env.GITHUB_SHA) || !isBucket(stateBucket) ||
      !/^[a-zA-Z0-9._/-]+\.tfstate$/.test(stateKey) || stateKey.includes('..')) {
    throw new Error('Invalid QA release scope or remote state configuration.');
  }
  const deployment = JSON.parse(process.env.QA_DEPLOYMENT_JSON);
  if (!deployment || typeof deployment !== 'object' || Array.isArray(deployment)) {
    throw new Error('Supply the approved QA deployment configuration.');
  }
  const entries = infrastructure ? [] : selectServices(process.env.SERVICES);
  if (!infrastructure && (!isSha(sha) || !isBucket(bucket) || !entries.length || deployment.runtime !== 'fargate' || deployment.start_fargate !== true)) {
    throw new Error('A rollout requires a published release SHA, selected services and the running QA Fargate configuration.');
  }
  const state = () => {
    const item = aws('s3api', 'head-object', '--bucket', stateBucket, '--key', stateKey, '--expected-bucket-owner', qa);
    if (!item.VersionId || item.VersionId === 'null' || !item.ETag || !['AES256', 'aws:kms'].includes(item.ServerSideEncryption)) {
      throw new Error('QA requires an existing encrypted and versioned Terraform state object.');
    }
    return { version: item.VersionId, etag: item.ETag };
  };
  const originalState = state();
  const previous = infrastructure ? {} : liveServices(services);
  const rollout = Object.fromEntries(entries.map(entry => [entry.name, {
    before: previous[entry.name].image,
    after: releaseImage(sha, entry, bucket, directory),
  }]));
  if (!infrastructure) {
    deployment.images = Object.fromEntries(services.map(entry => {
      const image = rollout[entry.name]?.after ?? previous[entry.name].image;
      return [entry.name, { repository: repository(entry), digest: image.split('@')[1] }];
    }));
  }

  const variables = join(directory, 'qa.tfvars.json');
  const planFile = join(directory, 'qa.tfplan');
  writeFileSync(variables, JSON.stringify({ deployment }), { mode: 0o600 });
  const { QA_DEPLOYMENT_JSON: _deployment, ...terraformEnv } = process.env;
  terraformEnv.TF_DATA_DIR = join(directory, 'terraform');
  terraformEnv.TF_WORKSPACE = 'default';
  const terraform = (operation, ...args) => run('terraform', [`-chdir=${root}`, operation, ...args],
    { label: `Terraform ${operation}`, env: terraformEnv });
  terraform('init', '-input=false', '-no-color', '-lockfile=readonly',
    `-backend-config=bucket=${stateBucket}`, `-backend-config=key=${stateKey}`);
  terraform('validate', '-no-color');
  terraform('plan', '-input=false', '-no-color', apply ? '-lock-timeout=2m' : '-lock=false', `-var-file=${variables}`, `-out=${planFile}`);
  if (JSON.stringify(originalState) !== JSON.stringify(state())) throw new Error('QA state changed during planning. Request a fresh plan.');
  const plan = JSON.parse(terraform('show', '-json', planFile));

  if (infrastructure) {
    if (plan.errored || plan.complete !== true) throw new Error('Terraform produced an incomplete infrastructure plan.');
    const counts = {};
    for (const { type, change } of managedChanges(plan)) {
      const label = `${type} ${change.actions.join('+')}`;
      counts[label] = (counts[label] ?? 0) + 1;
    }
    console.log(JSON.stringify(counts, null, 2));
    return;
  }

  const { count, fingerprint } = reviewRollout(plan, rollout, { originalState, revision: process.env.GITHUB_SHA, release: sha });
  for (const [name, images] of Object.entries(rollout)) {
    console.log(`${name}: ${images.before} -> ${images.after}`);
  }
  console.log(`QA plan fingerprint: ${fingerprint}. Managed changes: ${count}.`);
  if (!apply) {
    writeFileSync(join(process.env.RUNNER_TEMP, 'qa-plan-receipt.json'), JSON.stringify({
      run: process.env.GITHUB_RUN_ID,
      attempt: process.env.GITHUB_RUN_ATTEMPT,
      revision: process.env.GITHUB_SHA,
      release: sha,
      services: entries.map(entry => entry.name),
      fingerprint,
    }), { mode: 0o600 });
    return;
  }
  if (fingerprint !== process.env.REVIEWED_PLAN) throw new Error('The fresh plan does not match the approved QA fingerprint.');
  if (!count) return;
  terraform('apply', '-input=false', '-no-color', '-lock-timeout=2m', planFile);
  verifyHealth(entries, rollout, previous);
}

const directory = mkdtempSync(join(process.env.RUNNER_TEMP, 'qa-release-'));
try {
  release(directory);
} catch (error) {
  // JSON errors may include fragments of protected inputs.
  console.error(error instanceof SyntaxError ? 'Unable to parse a protected release or Terraform input.' : error.message);
  process.exitCode = 1;
} finally {
  rmSync(directory, { recursive: true, force: true });
}
