import { appendFileSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { selectServices } from './changes.mjs';
import { githubApi } from './github.mjs';
import { sameLogin, validLogin } from './governance.mjs';

export function validQaOperation(operation, env) {
  if (env.GITHUB_REF !== 'refs/heads/qa') return false;
  if (env.GITHUB_EVENT_NAME === 'workflow_dispatch') return ['plan', 'apply', 'infrastructure-plan'].includes(operation);
  return env.GITHUB_EVENT_NAME === 'push' && operation === 'plan' && env.RELEASE_SHA === env.GITHUB_SHA;
}

export function checkQaPlanRun(plan, current, { repository, revision, approver }) {
  if (!validLogin(approver) || !plan.actor?.login || !plan.triggering_actor?.login ||
      sameLogin(plan.actor.login, approver) || sameLogin(plan.triggering_actor.login, approver) ||
      plan.workflow_id !== current.workflow_id || !['workflow_dispatch', 'push'].includes(plan.event) ||
      plan.head_branch !== 'qa' || !sameLogin(plan.head_repository?.full_name, repository) ||
      plan.head_sha !== revision || plan.status !== 'completed' || plan.conclusion !== 'success' ||
      !Number.isSafeInteger(plan.run_attempt) || plan.run_attempt < 1) {
    throw new Error('The reviewed run must be a successful QA plan from this workflow revision, generated independently of the apply reviewer.');
  }
}

export function checkQaReceipt(record, scope) {
  if (record.run !== scope.run || record.attempt !== scope.attempt || record.revision !== scope.revision ||
      record.release !== scope.release || record.fingerprint !== scope.fingerprint ||
      !Array.isArray(record.services) || record.services.join(',') !== scope.services.join(',')) {
    throw new Error('The reviewed plan receipt does not match the requested QA rollout.');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const env = process.env;
  const { QA_DEPLOY_APPROVER: approver, REVIEWED_PLAN_RUN: run, REVIEWED_PLAN: fingerprint } = env;
  try {
    if (!validLogin(approver) || !sameLogin(env.GITHUB_ACTOR, approver) || !sameLogin(env.TRIGGERING_ACTOR, approver) ||
        !/^[1-9][0-9]*$/.test(run ?? '') || run === env.GITHUB_RUN_ID || !/^[a-f0-9]{64}$/.test(fingerprint ?? '')) {
      throw new Error('The configured QA reviewer must dispatch apply with an independent plan run ID and its fingerprint.');
    }
    if (process.argv[2] === 'run') {
      const api = githubApi(env);
      const [plan, current] = await Promise.all([api(`actions/runs/${run}`), api(`actions/runs/${env.GITHUB_RUN_ID}`)]);
      checkQaPlanRun(plan, current, { repository: env.GITHUB_REPOSITORY, revision: env.GITHUB_SHA, approver });
      appendFileSync(env.GITHUB_OUTPUT, `attempt=${plan.run_attempt}\n`);
    } else if (process.argv[2] === 'receipt') {
      const record = JSON.parse(readFileSync(join(env.RUNNER_TEMP, 'reviewed-qa-plan', 'qa-plan-receipt.json'), 'utf8'));
      checkQaReceipt(record, {
        run, attempt: env.PLAN_ATTEMPT, revision: env.GITHUB_SHA, release: env.RELEASE_SHA, fingerprint,
        services: selectServices(env.SERVICES).map(service => service.name),
      });
      console.log(`QA plan run ${run}, attempt ${env.PLAN_ATTEMPT}, reviewed by ${approver}.`);
    } else {
      throw new Error('Invalid QA approval check.');
    }
  } catch (error) {
    console.error(error instanceof SyntaxError ? 'Invalid QA plan receipt.' : error.message);
    process.exitCode = 1;
  }
}
