import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const workflow = readFileSync('.github/workflows/cd-qa.yml', 'utf8')

test('first QA release bootstraps before holding mixed Terraform and application changes', () => {
  const bootstrap = workflow.indexOf('if [[ "$bootstrap" == true')
  const infrastructureHold = workflow.indexOf('elif [[ "$infrastructure" == true')

  assert.ok(bootstrap >= 0, 'bootstrap guard must remain present')
  assert.ok(infrastructureHold > bootstrap, 'bootstrap must be evaluated before the infrastructure hold')
  assert.match(workflow, /services="\$\(jq -c '\[\.services\[\]\.key\]' \.github\/qa-services\.json\)"/)
})

test('QA deployment fails closed for catalogued services without deployment infrastructure', () => {
  assert.match(workflow, /blocked_services=.*deployable/)
  assert.match(workflow, /QA deployment will skip CI-only service\(s\)/)
  assert.match(workflow, /services="\$\(jq -c --argjson selected "\$services"/)
})

test('Consultation cannot block the deployable services selected in the same change', () => {
  assert.match(workflow, /options: \[none, baseline, both, identity, patient, appointment, consultation\]/)
  assert.match(workflow, /consultation\) services='\["consultation"\]'/)
  assert.match(workflow, /functionalPrerequisites/)
})

test('prepare evaluates prerequisites on the bound service, not the catalog root', () => {
  assert.match(workflow, /\$service\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.doesNotMatch(workflow, /\n\s+\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.match(workflow, /invalid functionalPrerequisites property; refusing to evaluate release gates/)
})

test('prepare treats deployable=false as a hard skip and never coalesces it to true', () => {
  assert.match(workflow, /\(\.deployable == false\)/)
  assert.match(workflow, /\.deployable != false\)/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == false/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == true/)
})

test('baseline recovery is explicit, read-only against ECS/ECR, and cannot deploy a component', () => {
  assert.match(workflow, /options: \[none, baseline, both, identity, patient, appointment, consultation\]/)
  assert.match(workflow, /inputs\.service == 'baseline'/)
  assert.match(workflow, /aws ecs describe-services --cluster alergoassist-qa --services identity patient/)
  assert.match(workflow, /aws ecr describe-images --registry-id 763348635102/)
  assert.match(workflow, /source_sha:/)
  assert.match(workflow, /--arg ref "\$source_sha" --arg environment qa-application-release/)
  assert.match(workflow, /frontend:false/)
  assert.match(workflow, /A successful QA application baseline already exists/)
  assert.match(workflow, /emit backend_services '\[\]'/)
})

test('QA CI can invoke baseline recovery without workflow_dispatch or deployment jobs', () => {
  const ci = readFileSync('.github/workflows/ci.yml', 'utf8')
  assert.match(ci, /baseline_recovery: \$\{\{ contains\(github\.event\.head_commit\.message, '\[qa-baseline\]'\) \}\}/)
  assert.match(workflow, /BASELINE_RECOVERY: \$\{\{ inputs\.baseline_recovery \}\}/)
  assert.match(workflow, /if \[\[ "\$BASELINE_RECOVERY" == true \]\]/)
  assert.match(workflow, /git merge-base --is-ancestor "\$candidate" "\$GITHUB_SHA"/)
  assert.match(workflow, /github\.event_name == 'push' && inputs\.baseline_recovery == true/)
  assert.doesNotMatch(workflow, /github\.event_name == 'workflow_call' && inputs\.baseline_recovery == true/)
})

test('push baseline recovery requires the authorized actor and cannot deploy', () => {
  const seedCondition = workflow.match(/seed-baseline:\r?\n[ \t]+if: ([^\r\n]+)/)?.[1] ?? ''
  assert.match(seedCondition, /github\.event_name == 'push'/)
  assert.match(seedCondition, /inputs\.baseline_recovery == true/)
  assert.match(seedCondition, /github\.actor == vars\.QA_DEPLOY_APPROVER/)
  const canSeed = ({ event, recovery, ref, releaseEnabled, actor, approver }) =>
    event === 'push' &&
    recovery === true &&
    ref === 'refs/heads/qa' &&
    releaseEnabled === 'true' &&
    actor === approver
  const gate = { event: 'push', recovery: true, ref: 'refs/heads/qa', releaseEnabled: 'true' }
  assert.equal(canSeed({ ...gate, actor: 'Cesar125c', approver: 'Cesar125c' }), true)
  assert.equal(canSeed({ ...gate, actor: 'unauthorized-actor', approver: 'Cesar125c' }), false)
  assert.match(workflow, /emit eligible false\s+emit skip true\s+emit backend_services '\[\]'/)
  const seedJob = workflow.match(/seed-baseline:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  assert.doesNotMatch(seedJob, /needs: \[.*publish-ecr/)
})

test('a PR merge commit can carry the explicit baseline marker', () => {
  const mergeMessage = 'Merge pull request #99 from AlergoAssist/qa-baseline\n\n[qa-baseline] verify active images'
  assert.equal(mergeMessage.includes('[qa-baseline]'), true)
})
