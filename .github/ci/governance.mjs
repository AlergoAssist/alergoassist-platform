import { execFileSync } from 'node:child_process';
import { appendFileSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { githubApi, githubPages } from './github.mjs';

const pullEvents = new Set(['pull_request', 'pull_request_review']);
const decisions = new Set(['APPROVED', 'CHANGES_REQUESTED', 'DISMISSED']);
export const sameLogin = (left, right) => Boolean(left && right && left.toLowerCase() === right.toLowerCase());
export const validLogin = value => /^[a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?$/i.test(value ?? '');
const sha = value => /^[a-f0-9]{40}$/.test(value ?? '') && !/^0+$/.test(value);

export function branchPolicy(pr, repository) {
  if (!sameLogin(pr?.base?.repo?.full_name, repository)) throw new Error('The pull request must target this repository.');
  if (pr.base.ref === 'qa' && /^KAN-.+$/.test(pr.head?.ref ?? '')) return 'qa';
  if (pr.base.ref === 'main' && pr.head?.ref === 'qa' && sameLogin(pr.head.repo?.full_name, repository)) return 'main';
  throw new Error('Branch policy permits KAN-* to qa and same-repository qa to main.');
}

export function professorReview(pr, reviews, approver) {
  if (!validLogin(approver)) throw new Error('Configure PRODUCTION_APPROVER with the professor’s GitHub login.');
  const mergeTime = pr.merged_at ? Date.parse(pr.merged_at) : Infinity;
  const latest = reviews
    .filter(review => sameLogin(review.user?.login, approver) && review.user.type === 'User' &&
      decisions.has(review.state) && Date.parse(review.submitted_at) <= mergeTime)
    .sort((first, second) => Date.parse(first.submitted_at) - Date.parse(second.submitted_at) || first.id - second.id)
    .at(-1);
  if (!sha(pr.head.sha) || latest?.state !== 'APPROVED' || latest.commit_id !== pr.head.sha) {
    throw new Error('The professor must approve the current head SHA with a valid review.');
  }
  return { login: latest.user.login, id: latest.id, sha: latest.commit_id, submitted: latest.submitted_at };
}

async function productionReceipt(pr, api, approver) {
  const review = professorReview(pr, await githubPages(api, `pulls/${pr.number}/reviews`), approver);
  return { pr: pr.number, head: review.sha, reviewer: review.login, review: review.id, submitted: review.submitted,
    ...(pr.merged_at ? { integrated: pr.merge_commit_sha, merged: pr.merged_at } : {}) };
}

export async function verifyIntegration(commit, branch, repository, api, approver) {
  const candidates = (await githubPages(api, `commits/${commit}/pulls`))
    .filter(pr => pr.merged_at && pr.merge_commit_sha === commit && pr.base?.ref === branch);
  if (candidates.length !== 1 || branchPolicy(candidates[0], repository) !== branch) {
    throw new Error(`Direct or unattributed update to ${branch} at ${commit.slice(0, 12)}.`);
  }
  const pr = candidates[0];
  if (branch === 'qa') return { pr: pr.number, integrated: commit };
  const current = await api(`pulls/${pr.number}`);
  if (branchPolicy(current, repository) !== branch || !current.merged_at || current.merge_commit_sha !== commit) {
    throw new Error('The integrated commit does not match the authorized production pull request.');
  }
  return productionReceipt(current, api, approver);
}

export async function verifyGovernance({ eventName, event, repository, ref, revision, approver, api, integrations }) {
  if (pullEvents.has(eventName)) {
    const pr = event.pull_request;
    const target = branchPolicy(pr, repository);
    if (target === 'qa') return [];
    if (!Number.isSafeInteger(pr.number) || pr.number < 1) throw new Error('Invalid pull request number.');
    const current = await api(`pulls/${pr.number}`);
    if (branchPolicy(current, repository) !== target || current.state !== 'open' || current.head.sha !== pr.head.sha) {
      throw new Error('The production pull request changed. Review its latest workflow run.');
    }
    return [await productionReceipt(current, api, approver)];
  }

  if (eventName === 'push') {
    if (!['refs/heads/qa', 'refs/heads/main'].includes(event.ref)) return [];
    if (event.created || event.deleted || event.forced || !sha(event.before) || !sha(event.after) ||
        ref !== event.ref || revision !== event.after) {
      throw new Error('Protected-branch audit rejected a creation, deletion, rewrite, or unknown push range.');
    }
    const commits = integrations(event.before, event.after);
    const receipts = [];
    for (const commit of commits) {
      receipts.push(await verifyIntegration(commit, event.ref.slice('refs/heads/'.length), repository, api, approver));
    }
    return receipts;
  }

  if (eventName === 'workflow_dispatch') {
    const inputs = event.inputs ?? {};
    const delivery = inputs.publish === 'true' || inputs.publish === true || (inputs.qa_operation && inputs.qa_operation !== 'none');
    if (!delivery) return [];
    if (ref !== 'refs/heads/qa' || !sha(revision)) throw new Error('AWS operations require a dispatch from QA.');
    return [await verifyIntegration(revision, 'qa', repository, api, approver)];
  }

  throw new Error('Unsupported branch policy event.');
}

function firstParentIntegrations(before, after) {
  const history = execFileSync('git', ['rev-list', '--first-parent', '--max-count=51', after], { encoding: 'utf8' })
    .trim().split('\n').map(commit => commit.trim());
  const boundary = history.indexOf(before);
  if (boundary < 1) throw new Error('The QA/main push lacks a verifiable first-parent integration range.');
  return history.slice(0, boundary).reverse();
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const env = process.env;
  const event = JSON.parse(readFileSync(env.GITHUB_EVENT_PATH, 'utf8'));
  try {
    const receipts = await verifyGovernance({
      eventName: env.GITHUB_EVENT_NAME, event, repository: env.GITHUB_REPOSITORY, ref: env.GITHUB_REF,
      revision: env.GITHUB_SHA, approver: env.PRODUCTION_APPROVER, api: githubApi(env), integrations: firstParentIntegrations,
    });
    const summary = ['Branch policy passed.', ...receipts.map(receipt => JSON.stringify(receipt))].join('\n\n');
    appendFileSync(env.GITHUB_STEP_SUMMARY, `${summary}\n`);
    console.log(summary);
  } catch (error) {
    appendFileSync(env.GITHUB_STEP_SUMMARY, `Branch policy or production approval failed. ${error.message}\n`);
    console.error(error.message);
    process.exitCode = 1;
  }
}
