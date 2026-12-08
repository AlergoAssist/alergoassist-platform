import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import test from 'node:test';
import { classify, detect, selectServices } from './changes.mjs';
import { reviewRollout } from './qa-plan.mjs';

const identity = 'backend/services/identity-service/src/main/java/Identity.java';
const patient = 'backend/services/patient-service/src/main/java/Patient.java';
const both = ['identity', 'patient'];
const cases = [
  ['Identity only', [identity], ['identity'], false],
  ['Patient only', [patient], ['patient'], false],
  ['Both services', [identity, patient], both, false],
  ['Shared dependency', ['backend/common/pom.xml'], both, false],
  ['Frontend only', ['frontend/src/App.tsx'], [], false],
  ['Documentation only', ['README.md', 'backend/services/identity-service/README.md'], [], false],
  ['Infrastructure only', ['infrastructure/terraform/environments/qa/main.tf'], [], true],
  ['No relevant changes', ['.editorconfig', 'branding/logo.png'], [], false],
  ['Service Dockerfile', ['backend/services/identity-service/Dockerfile'], ['identity'], false],
  ['Docker build context', ['backend/.dockerignore'], both, false],
  ['Shared reactor declaration', ['backend/services/patient-service/pom.xml'], both, false],
  ['Newman fixture', ['scripts/testing/run-identity-functional-ci.ps1'], both, false],
  ['Workflow change', ['.github/workflows/ci.yml'], both, true],
];

for (const [label, paths, expected, terraform] of cases) {
  test(label, () => {
    const result = classify(paths);
    assert.deepEqual(result.include.map(service => service.name), expected);
    assert.equal(result.terraform, terraform);
  });
}

test('manual calls select explicit modules and keep deployment separate', () => {
  assert.deepEqual(selectServices('patient').map(service => service.name), ['patient']);
  assert.deepEqual(selectServices('none'), []);
  assert.throws(() => selectServices('patient,patient'), /unique/);
  assert.throws(() => selectServices('unknown'), /service names/);
  assert.deepEqual(detect('workflow_dispatch', { inputs: { services: 'all', qa_operation: 'plan' } }, ''),
    { include: [], affected: [], frontend: false, webAffected: false, terraform: true, verifiedPush: false });
  assert.throws(() => detect('workflow_dispatch', { inputs: { publish: 'true', qa_operation: 'plan' } }, ''), /separately/);
  assert.throws(() => detect('workflow_dispatch', { inputs: { publish_web: true, qa_operation: 'apply' } }, ''), /separately/);
  assert.deepEqual(detect('workflow_dispatch', { inputs: { services: 'none', publish_web: 'true' } }, ''),
    { include: [], affected: [], frontend: true, webAffected: true, terraform: false, verifiedPush: false });
  assert.equal(detect('workflow_dispatch', { inputs: { services: 'identity', publish: 'true' } }, '').terraform, true);
});

test('pull requests and pushes compare exact commits and a missing QA base cannot publish', () => {
  const head = execFileSync('git', ['rev-parse', 'HEAD'], { encoding: 'utf8' }).trim();
  assert.deepEqual(detect('pull_request', { pull_request: { base: { sha: head } } }, head),
    { include: [], affected: [], frontend: false, webAffected: false, terraform: false, verifiedPush: false });
  assert.deepEqual(detect('push', { before: head }, head),
    { include: [], affected: [], frontend: false, webAffected: false, terraform: false, verifiedPush: true });
  const fallback = detect('push', { before: '0'.repeat(40), created: true, ref: 'refs/heads/qa' }, head);
  assert.deepEqual(fallback.include.map(service => service.name), both);
  assert.equal(fallback.verifiedPush, false);
  assert.equal(fallback.frontend, true);
  assert.deepEqual(fallback.affected, []);
});

test('selects Pages, application releases and test-only changes independently', () => {
  const mixed = classify([identity, 'frontend/src/App.tsx']);
  assert.deepEqual(mixed.affected.map(service => service.name), ['identity']);
  assert.equal(mixed.frontend, true);
  assert.equal(mixed.webAffected, true);
  const tests = classify(['frontend/src/App.test.tsx', 'backend/services/patient-service/src/test/java/PatientTest.java']);
  assert.deepEqual(tests.include.map(service => service.name), ['patient']);
  assert.deepEqual(tests.affected, []);
  assert.equal(tests.frontend, true);
  assert.equal(tests.webAffected, false);
  const pages = classify(['.github/ci/pages.mjs']);
  assert.deepEqual(pages.include, []);
  assert.equal(pages.webAffected, true);
  assert.equal(pages.terraform, false);
  const workflow = classify(['.github/workflows/ci.yml']);
  assert.deepEqual(workflow.affected, []);
  assert.equal(workflow.frontend, true);
  assert.equal(workflow.webAffected, false);
});

function fixture() {
  const rollout = { identity: { before: 'old-image', after: 'new-image' } };
  const containers = image => JSON.stringify([
    { name: 'prepare-scratch', image, user: '0:0' },
    { name: 'identity', image, user: '10001:10001' },
  ]);
  const stack = 'module.environment';
  const plan = {
    complete: true,
    resource_changes: [
      {
        mode: 'managed', type: 'aws_ecs_task_definition', address: `${stack}.aws_ecs_task_definition.app["identity"]`,
        change: {
          actions: ['delete', 'create'],
          before: { cpu: '512', container_definitions: containers('old-image'), arn: 'old-arn' },
          after: { cpu: '512', container_definitions: containers('new-image') },
          after_unknown: { arn: true, volume: [{}] },
        },
      },
      {
        mode: 'managed', type: 'aws_ecs_service', address: `${stack}.aws_ecs_service.app["identity"]`,
        change: {
          actions: ['update'],
          before: { name: 'identity', task_definition: 'old-arn' },
          after: { name: 'identity' },
          after_unknown: { task_definition: true },
        },
      },
    ],
  };
  return { plan, rollout };
}

test('the digest-only rollout yields a stable, state-bound fingerprint', () => {
  const { plan, rollout } = fixture();
  const result = reviewRollout(plan, rollout, { version: 'version-a' });
  assert.equal(result.count, 2);
  assert.match(result.fingerprint, /^[a-f0-9]{64}$/);
  plan.resource_changes.reverse();
  assert.equal(reviewRollout(plan, rollout, { version: 'version-a' }).fingerprint, result.fingerprint);
  assert.notEqual(reviewRollout(plan, rollout, { version: 'version-b' }).fingerprint, result.fingerprint);
});

test('blocks unselected infrastructure updates and partial plans', () => {
  const { plan, rollout } = fixture();
  plan.resource_changes.push({ mode: 'managed', type: 'aws_db_parameter_group', change: { actions: ['update'] } });
  assert.throws(() => reviewRollout(plan, rollout, {}), /Unexpected managed changes/);
  plan.resource_changes.pop();
  plan.complete = false;
  assert.throws(() => reviewRollout(plan, rollout, {}), /complete/);
});

test('accepts the provider representations of unset task fields with fault injection disabled', () => {
  const { plan, rollout } = fixture();
  const task = plan.resource_changes[0].change;
  Object.assign(task.before, {
    ipc_mode: '', pid_mode: '', task_role_arn: '', tags: {}, enable_fault_injection: false,
  });
  Object.assign(task.after, {
    ipc_mode: null, pid_mode: null, task_role_arn: null, tags: null, enable_fault_injection: false,
  });
  assert.equal(reviewRollout(plan, rollout, {}).count, 2);
});

test('rejects real task namespace, role, tag and fault-injection changes', () => {
  const cases = [
    ['ipc_mode', null, 'task'],
    ['pid_mode', '', 'task'],
    ['task_role_arn', null, 'arn:aws:iam::123456789012:role/example'],
    ['task_role_arn', 'arn:aws:iam::123456789012:role/example', null],
    ['tags', {}, { Owner: 'example' }],
    ['tags', { Owner: 'example' }, null],
    ['tags', {}, []],
    ['enable_fault_injection', false, true],
    ['enable_fault_injection', true, false],
  ];
  for (const [field, before, after] of cases) {
    const { plan, rollout } = fixture();
    const task = plan.resource_changes[0].change;
    task.before[field] = before;
    task.after[field] = after;
    assert.throws(() => reviewRollout(plan, rollout, {}), /task definition/, field);
  }
});

test('rejects unknown fault injection and unknown task roles even when unset values are equivalent', () => {
  for (const field of ['enable_fault_injection', 'task_role_arn']) {
    const { plan, rollout } = fixture();
    const task = plan.resource_changes[0].change;
    Object.assign(task.before, { task_role_arn: '', enable_fault_injection: false });
    Object.assign(task.after, { task_role_arn: null, enable_fault_injection: false });
    task.after_unknown[field] = true;
    assert.throws(() => reviewRollout(plan, rollout, {}), /task definition/, field);
  }
});

test('blocks service configuration, task permissions and incorrect images', () => {
  const { plan, rollout } = fixture();
  delete plan.resource_changes[0].change.after_unknown.volume;
  plan.resource_changes[0].change.after.cpu = '1024';
  assert.throws(() => reviewRollout(plan, rollout, {}), /task definition/);
  plan.resource_changes[0].change.after.cpu = '512';
  plan.resource_changes[1].change.after.name = 'patient';
  assert.throws(() => reviewRollout(plan, rollout, {}), /ECS service/);
  plan.resource_changes[1].change.after.name = 'identity';
  plan.resource_changes[0].change.after.container_definitions = plan.resource_changes[0].change.before.container_definitions;
  assert.throws(() => reviewRollout(plan, rollout, {}), /Unexpected ECS task containers or image/);
});

test('an already deployed digest requires no infrastructure mutation', () => {
  const plan = { complete: true, resource_changes: [] };
  assert.equal(reviewRollout(plan, { identity: { before: 'same', after: 'same' } }, {}).count, 0);
});
