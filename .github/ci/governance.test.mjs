import assert from 'node:assert/strict';
import test from 'node:test';
import { branchPolicy, professorReview, verifyGovernance, verifyIntegration } from './governance.mjs';
import { ciFailures } from './ci-result.mjs';
import { githubPages } from './github.mjs';
import { checkQaPlanRun, checkQaReceipt, validQaOperation } from './qa-approval.mjs';

const repository = 'AlergoAssist/alergoassist-platform';
const before = 'a'.repeat(40);
const head = 'b'.repeat(40);
const integrated = 'c'.repeat(40);
const professor = 'course-reviewer';
const repo = { full_name: repository };

function pull(source, target, sourceRepo = repo) {
  return { number: 25, state: 'open', head: { ref: source, sha: head, repo: sourceRepo }, base: { ref: target, repo } };
}

function review(state = 'APPROVED', commit = head, login = professor, id = 1) {
  return { user: { login, type: 'User' }, state, commit_id: commit, id, submitted_at: '2026-12-07T10:00:00Z' };
}

function mockApi(routes) {
  return async route => {
    assert.ok(Object.hasOwn(routes, route), `Unexpected API call: ${route}`);
    return routes[route];
  };
}

test('permits KAN branches to QA and same-repository QA to main', () => {
  assert.equal(branchPolicy(pull('KAN-25', 'qa'), repository), 'qa');
  assert.equal(branchPolicy(pull('KAN-25', 'qa', { full_name: 'student/fork' }), repository), 'qa');
  assert.equal(branchPolicy(pull('qa', 'main'), repository), 'main');
});

test('rejects unauthorized branch combinations and fork QA to main', () => {
  for (const pr of [
    pull('KAN-25', 'main'), pull('qa', 'main', { full_name: 'student/fork' }), pull('feature', 'qa'),
    pull('qa', 'KAN-25'), pull('main', 'qa'), pull('KAN-', 'qa'), { ...pull('qa', 'main'), base: { ref: 'main' } },
  ]) assert.throws(() => branchPolicy(pr, repository), /policy|target/);
});

test('requires the configured professor and the current head SHA', () => {
  const pr = pull('qa', 'main');
  assert.equal(professorReview(pr, [review('APPROVED', head, professor.toUpperCase())], professor).sha, head);
  assert.throws(() => professorReview(pr, [review('APPROVED', head, 'someone-else')], professor), /approve/);
  assert.throws(() => professorReview(pr, [review('APPROVED', before)], professor), /current head SHA/);
  assert.throws(() => professorReview(pr, [review()], ''), /PRODUCTION_APPROVER/);
});

test('ignores comments and pending reviews but blocks withdrawn or superseded approval', () => {
  const pr = pull('qa', 'main');
  assert.equal(professorReview(pr, [review(), review('COMMENTED', head, professor, 2), review('PENDING', head, professor, 3)], professor).id, 1);
  assert.throws(() => professorReview(pr, [review(), review('DISMISSED', head, professor, 2)], professor), /approve/);
  assert.throws(() => professorReview(pr, [review(), review('CHANGES_REQUESTED', head, professor, 2)], professor), /approve/);
  assert.equal(professorReview(pr, [review('DISMISSED'), review('APPROVED', head, professor, 2)], professor).id, 2);
});

test('approval re-evaluates submitted review and rejects stale PR events', async () => {
  const pr = pull('qa', 'main');
  const api = mockApi({ 'pulls/25': pr, 'pulls/25/reviews?per_page=100&page=1': [review()] });
  const receipts = await verifyGovernance({ eventName: 'pull_request_review', event: { pull_request: pr }, repository, approver: professor, api });
  assert.equal(receipts[0].review, 1);
  const stale = { ...pr, head: { ...pr.head, sha: before } };
  await assert.rejects(verifyGovernance({ eventName: 'pull_request', event: { pull_request: stale }, repository, approver: professor, api }), /changed/);
  assert.deepEqual(await verifyGovernance({
    eventName: 'pull_request', event: { pull_request: pull('KAN-25', 'qa') }, repository, api: mockApi({}),
  }), []);
});

test('associates each protected push integration with its merged PR and rejects direct commits', async () => {
  const pr = { ...pull('KAN-25', 'qa'), merged_at: '2026-12-07T11:00:00Z', merge_commit_sha: integrated };
  const path = `commits/${integrated}/pulls?per_page=100&page=1`;
  const scope = {
    eventName: 'push', event: { ref: 'refs/heads/qa', before, after: integrated },
    ref: 'refs/heads/qa', revision: integrated, repository, integrations: () => [integrated],
  };
  assert.deepEqual(await verifyGovernance({ ...scope, api: mockApi({ [path]: [pr] }) }), [{ pr: 25, integrated }]);
  await assert.rejects(verifyGovernance({ ...scope, api: mockApi({ [path]: [] }) }), /Direct or unattributed/);
  await assert.rejects(verifyGovernance({ ...scope, event: { ...scope.event, forced: true }, api: mockApi({}) }), /rewrite/);
  await assert.rejects(verifyGovernance({
    ...scope, integrations: () => [head, integrated],
    api: mockApi({ [path]: [pr], [`commits/${head}/pulls?per_page=100&page=1`]: [] }),
  }), /Direct or unattributed/);
});

test('a QA delivery dispatch cannot bypass an unattributed head', async () => {
  const scope = {
    eventName: 'workflow_dispatch', event: { inputs: { publish: 'true' } }, repository,
    ref: 'refs/heads/qa', revision: integrated,
  };
  await assert.rejects(verifyGovernance({ ...scope, api: mockApi({ [`commits/${integrated}/pulls?per_page=100&page=1`]: [] }) }), /unattributed/);
  await assert.rejects(verifyGovernance({ ...scope, ref: 'refs/heads/KAN-25', api: mockApi({}) }), /from QA/);
});

test('audits the exact main commit and rejects approvals submitted after merge', async () => {
  const pr = { ...pull('qa', 'main'), state: 'closed', merged_at: '2026-12-07T11:00:00Z', merge_commit_sha: integrated };
  const routes = { [`commits/${integrated}/pulls?per_page=100&page=1`]: [pr], 'pulls/25': pr };
  const reviews = 'pulls/25/reviews?per_page=100&page=1';
  assert.equal((await verifyIntegration(integrated, 'main', repository, mockApi({ ...routes, [reviews]: [review()] }), professor)).integrated, integrated);
  await assert.rejects(verifyIntegration(integrated, 'main', repository, mockApi({
    ...routes, [reviews]: [{ ...review(), submitted_at: '2026-12-07T11:01:00Z' }],
  }), professor), /approve/);
});

test('fetches each review page that can affect the final decision', async () => {
  const results = await githubPages(mockApi({
    'pulls/25/reviews?per_page=100&page=1': Array(100).fill(review()),
    'pulls/25/reviews?per_page=100&page=2': [review('DISMISSED', head, professor, 101)],
  }), 'pulls/25/reviews');
  assert.equal(results.length, 101);
  assert.throws(() => professorReview(pull('qa', 'main'), results, professor), /approve/);
});

const results = {
  governance: 'success', changes: 'success', scan: 'success',
  hasServices: 'false', runTerraform: 'false', runFrontend: 'false',
  service: 'skipped', terraform: 'skipped', frontend: 'skipped',
};

test('QA pushes can plan their own SHA without obtaining an apply path', () => {
  const env = { GITHUB_REF: 'refs/heads/qa', GITHUB_EVENT_NAME: 'push', GITHUB_SHA: head, RELEASE_SHA: head };
  assert.equal(validQaOperation('plan', env), true);
  assert.equal(validQaOperation('apply', env), false);
  assert.equal(validQaOperation('infrastructure-plan', env), false);
  assert.equal(validQaOperation('plan', { ...env, RELEASE_SHA: '0'.repeat(40) }), false);
  assert.equal(validQaOperation('plan', { ...env, GITHUB_REF: 'refs/heads/main' }), false);
  assert.equal(validQaOperation('apply', { ...env, GITHUB_EVENT_NAME: 'workflow_dispatch' }), true);
});

test('deploy credentials require a custom policy allowing only the branch qa', async () => {
  const environment = { deployment_branch_policy: { custom_branch_policies: true, protected_branches: false } };
  const rules = { total_count: 1, branch_policies: [{ name: 'qa', type: 'branch' }] };
  const api = (settings, policies) => async path => path.includes('deployment-branch-policies') ? policies : settings;
  await requireQaEnvironment(api(environment, rules), 'qa-pages', 'refs/heads/qa');
  await assert.rejects(requireQaEnvironment(api(environment, rules), 'qa-pages', 'refs/heads/KAN-26'), /approved/);
  await assert.rejects(requireQaEnvironment(api({}, rules), 'qa-aws', 'refs/heads/qa'), /only the QA branch/);
  await assert.rejects(requireQaEnvironment(api(environment, { ...rules, total_count: 2 }), 'qa-shared', 'refs/heads/qa'), /only the QA branch/);
  await assert.rejects(requireQaEnvironment(api(environment, { ...rules, branch_policies: [{ name: 'qa', type: 'tag' }] }),
    'qa-pages', 'refs/heads/qa'), /only the QA branch/);
});

test('CI result passes either selected successes or unselected skips', () => {
  assert.deepEqual(ciFailures(results), []);
  assert.deepEqual(ciFailures({ ...results, hasServices: 'true', runTerraform: 'true', service: 'success', terraform: 'success' }), []);
  assert.deepEqual(ciFailures({ ...results, runFrontend: 'true', frontend: 'success' }), []);
});

test('CI result rejects failed or canceled mandatory jobs and selected jobs skipped for any reason', () => {
  assert.match(ciFailures({ ...results, hasServices: undefined })[0], /did not report/);
  for (const key of ['governance', 'changes', 'scan']) {
    for (const value of ['failure', 'cancelled', 'skipped']) assert.equal(ciFailures({ ...results, [key]: value }).length, 1);
  }
  for (const state of ['failure', 'cancelled', 'skipped']) {
    assert.equal(ciFailures({ ...results, hasServices: 'true', service: state }).length, 1);
    assert.equal(ciFailures({ ...results, runTerraform: 'true', terraform: state }).length, 1);
    assert.equal(ciFailures({ ...results, runFrontend: 'true', frontend: state }).length, 1);
  }
});

test('QA approval requires a different actor and a successful plan from this workflow and revision', () => {
  const plan = {
    actor: { login: 'qa-planner' }, triggering_actor: { login: 'qa-planner' },
    event: 'workflow_dispatch', head_branch: 'qa', head_repository: repo, head_sha: head,
    workflow_id: 25, status: 'completed', conclusion: 'success', run_attempt: 1,
  };
  const scope = { repository, revision: head, approver: 'qa-reviewer' };
  const current = { workflow_id: 25 };
  assert.doesNotThrow(() => checkQaPlanRun(plan, current, scope));
  assert.doesNotThrow(() => checkQaPlanRun({ ...plan, event: 'push' }, current, scope));
  for (const invalid of [
    { actor: { login: scope.approver } }, { triggering_actor: { login: scope.approver } },
    { head_sha: before }, { conclusion: 'cancelled' }, { workflow_id: 26 }, { head_repository: { full_name: 'student/fork' } },
  ]) assert.throws(() => checkQaPlanRun({ ...plan, ...invalid }, current, scope), /independently/);
});

test('QA receipt binds the plan run attempt, SHA, service set and fingerprint', () => {
  const scope = { run: '25', attempt: '2', revision: head, release: before, services: ['identity'], fingerprint: 'f'.repeat(64) };
  assert.doesNotThrow(() => checkQaReceipt({ ...scope }, scope));
  for (const invalid of [
    { run: '26' }, { attempt: '1' }, { revision: before }, { release: head }, { services: ['patient'] }, { fingerprint: '0'.repeat(64) },
  ]) assert.throws(() => checkQaReceipt({ ...scope, ...invalid }, scope), /does not match/);
});
import { requireQaEnvironment } from './github.mjs';
