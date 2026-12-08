import { createHash } from 'node:crypto';

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
  }
  return value;
}

function omit(object, keys) {
  return Object.fromEntries(Object.entries(object ?? {}).filter(([key]) => !keys.includes(key)));
}

function same(first, second) {
  return JSON.stringify(canonical(first)) === JSON.stringify(canonical(second));
}

function hasUnknown(value) {
  return value === true || (value && typeof value === 'object' && Object.values(value).some(hasUnknown));
}

function comparableTaskDefinition(definition, computed) {
  const attributes = omit(definition, ['container_definitions', ...computed]);
  // The AWS provider reads unset ECS fields as empty values but plans them as null.
  for (const key of ['ipc_mode', 'pid_mode', 'task_role_arn']) {
    if (attributes[key] === '') attributes[key] = null;
  }
  const tags = attributes.tags;
  if (tags && typeof tags === 'object' && !Array.isArray(tags) && Object.keys(tags).length === 0) {
    attributes.tags = null;
  }
  return attributes;
}

function taskContainers(definitions, image, service) {
  const containers = JSON.parse(definitions);
  if (containers.length !== 2 || !['prepare-scratch', service].every(name =>
    containers.some(container => container.name === name && container.image === image))) {
    throw new Error(`Unexpected ECS task containers or image for ${service}.`);
  }
  return containers.map(container => omit(container, ['image'])).sort((a, b) => a.name.localeCompare(b.name));
}

export function managedChanges(plan) {
  return (plan.resource_changes ?? []).filter(entry => entry.mode === 'managed' && !same(entry.change.actions, ['no-op']));
}

export function reviewRollout(plan, rollout, context) {
  const expected = new Map();
  for (const [name, images] of Object.entries(rollout)) {
    if (images.before !== images.after) {
      expected.set(`module.environment.aws_ecs_task_definition.app["${name}"]`, { name, images, task: true });
      expected.set(`module.environment.aws_ecs_service.app["${name}"]`, { name, images, task: false });
    }
  }

  const changes = managedChanges(plan);
  const unexpected = changes.filter(entry => !expected.has(entry.address));
  if (unexpected.length) {
    const summary = unexpected.map(entry => `${entry.type} ${entry.change.actions.join('+')}`).join(', ');
    throw new Error(`Unexpected managed changes in the QA rollout plan: ${summary}.`);
  }
  if (plan.errored || plan.complete !== true || changes.length !== expected.size) {
    throw new Error('The QA plan must be complete and contain exactly the selected task definition and service changes.');
  }
  for (const { address, change } of changes) {
    const target = expected.get(address);
    if (!target || !change.before || !change.after) throw new Error('The plan contains a change outside the selected QA rollout.');
    const { name, images, task } = target;
    const { before, after, after_unknown: unknown } = change;
    if (task) {
      const computed = ['arn', 'arn_without_revision', 'id', 'revision'];
      // The provider may recalculate default tags even when configured tags are unchanged.
      if (unknown?.tags_all === true) computed.push('tags_all');
      if (!same(change.actions, ['delete', 'create']) && !same(change.actions, ['create', 'delete'])) {
        throw new Error(`Expected an ECS task definition revision for ${name}.`);
      }
      if (!same(comparableTaskDefinition(before, computed), comparableTaskDefinition(after, computed)) ||
          hasUnknown(omit(unknown, computed)) ||
          !same(taskContainers(before.container_definitions, images.before, name), taskContainers(after.container_definitions, images.after, name))) {
        throw new Error(`The task definition plan changes more than the image for ${name}.`);
      }
    } else {
      if (!same(change.actions, ['update']) || unknown?.task_definition !== true ||
          !same(omit(before, ['task_definition']), omit(after, ['task_definition'])) ||
          hasUnknown(omit(unknown, ['task_definition']))) {
        throw new Error(`The ECS service plan changes more than the task revision for ${name}.`);
      }
    }
  }
  const fingerprint = createHash('sha256').update(JSON.stringify(canonical({
    context,
    rollout,
    changes: changes.sort((a, b) => a.address.localeCompare(b.address)),
    drift: plan.resource_drift ?? [],
  }))).digest('hex');
  return { count: changes.length, fingerprint };
}
