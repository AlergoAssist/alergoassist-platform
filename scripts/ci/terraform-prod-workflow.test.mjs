import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const workflow = await readFile(new URL('../../.github/workflows/terraform-prod.yml', import.meta.url), 'utf8');

test('PR validation is backendless and does not expose PROD credentials', () => {
  assert.match(workflow, /if: github\.event_name == 'pull_request'/);
  assert.match(workflow, /init -backend=false -input=false -lockfile=readonly/);
  assert.match(workflow, /terraform fmt -check -recursive/);
  assert.doesNotMatch(workflow.slice(0, workflow.indexOf('  plan:')), /secrets\.PROD_/);
});

test('plan is manual, main-only, account-bound and serialized with CD', () => {
  const plan = workflow.slice(workflow.indexOf('  plan:'), workflow.indexOf('  apply:'));
  assert.match(plan, /workflow_dispatch/);
  assert.match(plan, /github\.ref == 'refs\/heads\/main'/);
  assert.match(plan, /vars\.PROD_TERRAFORM_ENABLED == 'true'/);
  assert.match(plan, /allowed-account-ids: \$\{\{ vars\.PROD_AWS_ACCOUNT_ID \}\}/);
  assert.match(plan, /get-caller-identity/);
  assert.match(workflow, /PROD_OPERATION_LOCK_KEY: alergoassist\/prod\/operations\.lock/);
  assert.match(plan, /-lockfile=readonly/);
  assert.match(plan, /use_lockfile=true/);
  assert.match(plan, /retention-days: 1/);
  assert.match(plan, /terraform show -json/);
  assert.match(plan, /openssl enc -aes-256-cbc -pbkdf2 -salt/);
  assert.match(plan, /plan_hmac=.*openssl dgst -sha256 -hmac/);
  assert.match(plan, /prod\.tfplan\.enc/);
  assert.doesNotMatch(plan, /path:\s*\|[\s\S]*prod\.tfplan\s*$/m);
  assert.match(plan, /academic_http/);
});

test('apply consumes the exact approved plan only after identity checks', () => {
  const apply = workflow.slice(workflow.indexOf('  apply:'));
  assert.match(apply, /environment: prod-terraform-apply/);
  assert.match(apply, /head_sha.*GITHUB_SHA|head_sha.*= \"\$GITHUB_SHA\"/s);
  assert.match(apply, /gh run download/);
  assert.match(apply, /openssl enc -d -aes-256-cbc -pbkdf2/);
  assert.match(apply, /sha256sum.*prod\.tfplan/);
  assert.match(apply, /plan_hmac=.*openssl dgst -sha256 -hmac/);
  assert.match(apply, /\.plan_hmac == \$hmac/);
  assert.match(apply, /terraform apply .*prod\.tfplan/);
  assert.doesNotMatch(apply, /terraform plan/);
  assert.match(apply, /-backend-config="key=\$STATE_KEY"/);
});

test('production roots and state keys are explicit', () => {
  assert.match(workflow, /options: \[prod, prod-web\]/);
  assert.match(workflow, /alergoassist\/prod\/terraform\.tfstate/);
  assert.match(workflow, /alergoassist\/prod\/web\.tfstate/);
  assert.match(workflow, /PROD_WEB_HTTP_APPROVED/);
  assert.match(workflow, /Academic HTTP requires/);
});
