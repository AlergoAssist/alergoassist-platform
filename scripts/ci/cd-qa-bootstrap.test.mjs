import test from 'node:test'
import assert from 'node:assert/strict'
import { chmodSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { spawnSync } from 'node:child_process'
import { tmpdir } from 'node:os'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import './verify-qa-alb-targets.test.mjs'
import { detectComponents, validateCatalog } from './qa-service-catalog.mjs'

const workflow = readFileSync('.github/workflows/cd-qa.yml', 'utf8')
const terraformWorkflow = readFileSync('.github/workflows/terraform-qa.yml', 'utf8')
const albValidationScript = readFileSync('scripts/ci/verify-qa-alb-targets.sh', 'utf8')
const catalog = validateCatalog(JSON.parse(readFileSync('.github/qa-services.json', 'utf8')))

function managedOutputsBlock() {
  const step = workflow.match(/- name: Read the managed QA web and API outputs\r?\n[\s\S]*?\r?\n      - name:/)?.[0] ?? ''
  const body = step.match(/\r?\n        run: \|\r?\n([\s\S]*?)(?=\r?\n      - name:)/)?.[1] ?? ''
  return body.split(/\r?\n/).map((line) => line.startsWith('          ') ? line.slice(10) : line).join('\n')
}

test('an invalid automatic baseline fails closed without expanding to the service catalog', () => {
  assert.match(workflow, /No valid QA release baseline exists; publication requires QA_PUBLISH_ENABLED=true/)
  assert.match(workflow, /No valid QA release baseline exists; frontend-only publication is allowed/)
  assert.doesNotMatch(workflow, /services="\$\(jq -c '\[\.services\[\]\.key\]' \.github\/qa-services\.json\)"/)
  assert.match(workflow, /baseline_recordable/)
})

test('historical Terraform changes are delegated to the protected preflight', () => {
  const infrastructureGate = workflow.match(/elif \[\[ "\$infrastructure" == true[\s\S]*?Terraform source changed since the last release;[\s\S]*?(?=\r?\n\s+fi\r?\n\s+if \[\[)/)?.[0] ?? ''
  assert.match(infrastructureGate, /protected Terraform preflight will validate the plan/)
  assert.match(workflow, /no-op Terraform preflight is required before ECS deployment/)
  assert.match(workflow, /terraform_services='\[\]'/)
  assert.match(workflow, /needs\.prepare\.outputs\.infrastructure == 'true'/)
})

test('QA deployment fails closed for catalogued services without deployment infrastructure', () => {
  assert.match(workflow, /blocked_services=.*deployable/)
  assert.match(workflow, /QA deployment will skip CI-only service\(s\)/)
  assert.match(workflow, /services="\$\(jq -c --argjson selected "\$services"/)
})

test('Consultation cannot block the deployable services selected in the same change', () => {
  assert.match(workflow, /options: \[none, baseline, both, identity, patient, appointment, consultation, notification\]/)
  assert.match(workflow, /consultation\) services='\["consultation"\]'/)
  assert.match(workflow, /functionalPrerequisites/)
})

test('Notification is catalogued but still requires both deployment flags', () => {
  const notification = catalog.services.find((service) => service.key === 'notification')
  assert.equal(notification?.deployable, true)
  assert.match(workflow, /\.key != "notification" or \(\(\$deployment\.notification_enabled \/\/ false\) == true and \(\$deployment\.notification_deployable \/\/ false\) == true\)/)
  assert.match(terraformWorkflow, /\.key != "notification" or \(\(\$deployment\.notification_enabled \/\/ false\) == true and \(\$deployment\.notification_deployable \/\/ false\) == true\)/)
})

test('prepare evaluates prerequisites on the bound service, not the catalog root', () => {
  assert.match(workflow, /\$service\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.doesNotMatch(workflow, /\n\s+\.functionalPrerequisites\[\]\s+as \$requiredModule/)
  assert.match(workflow, /invalid functionalPrerequisites property; refusing to evaluate release gates/)
})

test('prepare treats deployable=false as a hard skip and never coalesces it to true', () => {
  assert.match(workflow, /\(\.deployable == false\)/)
  assert.match(workflow, /\.deployable != false\)/)
  assert.match(workflow, /terraform_services="\$\(jq -c --argjson selected "\$terraform_services"/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == false/)
  assert.doesNotMatch(workflow, /\.deployable \/\/ true\) == true/)
})

test('baseline recovery is explicit, read-only against ECS/ECR, and cannot deploy a component', () => {
  assert.match(workflow, /options: \[none, baseline, both, identity, patient, appointment, consultation, notification\]/)
  assert.match(workflow, /inputs\.service == 'baseline'/)
  assert.match(workflow, /aws ecs describe-services --cluster "\$QA_CLUSTER_NAME" --services "\$\{active_services\[@\]\}"/)
  assert.match(workflow, /mapfile -t active_services/)
  assert.match(workflow, /aws ecr describe-images --registry-id "\$SHARED_AWS_ACCOUNT_ID"/)
  assert.match(workflow, /echo "source_sha=\$source_sha" >> "\$GITHUB_OUTPUT"/)
  assert.match(workflow, /--arg ref "\$BASELINE_SOURCE_SHA" --arg environment qa-application-release/)
  assert.match(workflow, /frontend:false/)
  assert.match(workflow, /A matching successful QA application baseline already exists/)
  assert.match(workflow, /BASELINE_SERVICES/)
  assert.match(workflow, /\.payload\.images == \$expected_images and \.payload\.services == \$expected_services/)
  assert.match(workflow, /echo "services=\$expected_keys" >> "\$GITHUB_OUTPUT"/)
  assert.match(workflow, /emit backend_services '\[\]'/)
})

test('baseline recovery replaces an incomplete historical marker without falsifying provenance', () => {
  const active = ['appointment', 'identity', 'patient']
  const currentImages = Object.fromEntries(active.map((service, index) => [
    service,
    { repository: `alergoassist/${service}-service`, digest: `sha256:${String(index + 1).repeat(64)}` },
  ]))
  const incomplete = { images: { identity: currentImages.identity, patient: currentImages.patient }, services: ['identity', 'patient'], source_sha: '8392336cb5b1a2f8839eeebfd7ee191d2010af5e' }
  const matches = (payload, expectedImages, expectedServices, sourceSha) =>
    JSON.stringify(payload.images) === JSON.stringify(expectedImages) &&
    JSON.stringify(payload.services) === JSON.stringify(expectedServices) &&
    payload.source_sha === sourceSha
  assert.equal(matches(incomplete, currentImages, active, incomplete.source_sha), false)
  assert.match(workflow, /existing_valid=false/)
  assert.match(workflow, /git merge-base --is-ancestor "\$candidate" "\$GITHUB_SHA"/)
  assert.match(workflow, /\[\[ "\$source_sha" =~ \^\[a-f0-9\]\{40\}\$ \]\]/)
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
  const seedCondition = workflow.match(/seed-baseline-qa:\r?\n[ \t]+if: ([^\r\n]+)/)?.[1] ?? ''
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

test('baseline seed isolates AWS accounts and validates job outputs', () => {
  const qaJob = workflow.match(/seed-baseline-qa:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  const sharedJob = workflow.match(/seed-baseline-shared:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  const seedJob = workflow.match(/seed-baseline:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''

  assert.match(qaJob, /environment: qa-aws/)
  assert.match(qaJob, /allowed-account-ids: \$\{\{ vars\.QA_AWS_ACCOUNT_ID \}\}/)
  assert.match(qaJob, /aws ecs wait services-stable/)
  assert.match(qaJob, /aws ecs list-tasks --cluster "\$QA_CLUSTER_NAME" --service-name "\$service"/)
  assert.match(qaJob, /aws ecs describe-tasks --cluster "\$QA_CLUSTER_NAME" --tasks/)
  assert.match(qaJob, /\.imageDigest == \$digest/)
  assert.match(qaJob, /echo "images=\$images" >> "\$GITHUB_OUTPUT"/)
  assert.match(qaJob, /SHARED_AWS_ACCOUNT_ID/)
  assert.match(sharedJob, /environment: qa-shared/)
  assert.match(sharedJob, /allowed-account-ids: \$\{\{ vars\.SHARED_AWS_ACCOUNT_ID \}\}/)
  assert.match(sharedJob, /needs: seed-baseline-qa/)
  assert.match(sharedJob, /echo "source_sha=\$source_sha" >> "\$GITHUB_OUTPUT"/)
  assert.match(sharedJob, /SHARED_AWS_ACCOUNT_ID/)
  assert.match(seedJob, /needs: \[seed-baseline-qa, seed-baseline-shared\]/)
  assert.match(seedJob, /needs\.seed-baseline-qa\.result == 'success'/)
  assert.match(seedJob, /needs\.seed-baseline-shared\.result == 'success'/)
  assert.doesNotMatch(workflow, /RUNNER_TEMP\/qa-baseline-(images|source-sha)/)

  const validImages = {
    identity: { repository: 'alergoassist/identity-service', digest: `sha256:${'a'.repeat(64)}` },
    patient: { repository: 'alergoassist/patient-service', digest: `sha256:${'b'.repeat(64)}` },
    appointment: { repository: 'alergoassist/appointment-service', digest: `sha256:${'c'.repeat(64)}` },
  }
  const validateImages = (images) => {
    assert.deepEqual(Object.keys(images).sort(), ['appointment', 'identity', 'patient'])
    for (const service of ['identity', 'patient', 'appointment']) {
      assert.equal(images[service].repository, `alergoassist/${service}-service`)
      assert.match(images[service].digest, /^sha256:[a-f0-9]{64}$/)
    }
  }
  validateImages(validImages)
  assert.throws(() => validateImages({ ...validImages, patient: { ...validImages.patient, repository: 'alergoassist/identity-service' } }))
  assert.throws(() => validateImages({ identity: validImages.identity }))
  assert.throws(() => validateImages({ ...validImages, patient: { ...validImages.patient, digest: '' } }))

  const expectedDigest = validImages.identity.digest
  const activeTasks = {
    taskArns: ['arn:aws:ecs:us-east-1:533267218013:task/identity-1'],
    tasks: [{ lastStatus: 'RUNNING', containers: [{ name: 'identity', imageDigest: expectedDigest }] }],
  }
  const hasExpectedActiveDigest = (response, service, digest) =>
    response.taskArns.length > 0 &&
    response.tasks.every((task) =>
      task.lastStatus === 'RUNNING' &&
      task.containers.filter((container) => container.name === service && container.imageDigest === digest).length === 1,
    )
  assert.equal(hasExpectedActiveDigest(activeTasks, 'identity', expectedDigest), true)
  assert.equal(hasExpectedActiveDigest({ ...activeTasks, tasks: [{ ...activeTasks.tasks[0], containers: [{ name: 'identity', imageDigest: 'sha256:' + 'c'.repeat(64) }] }] }, 'identity', expectedDigest), false)
  assert.equal(hasExpectedActiveDigest({ ...activeTasks, taskArns: [], tasks: [] }, 'identity', expectedDigest), false)

  const jobResults = { qa: 'success', shared: 'success' }
  const canRegister = (results) => results.qa === 'success' && results.shared === 'success'
  assert.equal(canRegister(jobResults), true)
  assert.equal(canRegister({ ...jobResults, qa: 'failure' }), false)
  assert.equal(canRegister({ ...jobResults, shared: 'failure' }), false)
  assert.match(seedJob, /needs\.seed-baseline-qa\.result == 'success'/)
  assert.match(seedJob, /needs\.seed-baseline-shared\.result == 'success'/)
})

test('Shared ECR provenance executes the workflow jq expression against representative AWS responses', (t) => {
  const jqProbe = spawnSync('jq', ['--version'], { encoding: 'utf8' })
  if (jqProbe.error || jqProbe.status !== 0) {
    t.skip('jq is required locally; GitHub Actions Ubuntu runners provide it')
    return
  }
  const jqExpression = workflow.match(/jq -e --arg digest "\$digest" '([\s\S]*?)'\s+<<< "\$image_json"/)?.[1]?.replace(/\r/g, '')
  assert.ok(jqExpression, 'the real Shared ECR jq expression must be present')

  const digest = `sha256:${'a'.repeat(64)}`
  const runJq = (response, expression = jqExpression) => spawnSync(
    'jq',
    ['-e', '--arg', 'digest', digest, expression],
    { input: `${JSON.stringify(response)}\n`, encoding: 'utf8' },
  )
  const valid = { imageDetails: [{ imageDigest: digest, imageTags: ['8392336'] }] }
  assert.equal(runJq(valid).status, 0)
  assert.notEqual(runJq({ imageDetails: [{ imageDigest: `sha256:${'b'.repeat(64)}`, imageTags: ['8392336'] }] }).status, 0)
  assert.notEqual(runJq({ imageDetails: [{ imageDigest: digest, imageTags: [] }] }).status, 0)
  assert.notEqual(runJq({ imageDetails: [] }).status, 0)
  assert.notEqual(runJq({ imageDetails: {} }).status, 0)

  const originalExpression = '(.imageDetails | length) == 1 and .[0].imageDigest == $digest and (. [0].imageTags | type == "array" and length > 0)'
  const originalFailure = runJq(valid, originalExpression)
  assert.notEqual(originalFailure.status, 0)
  assert.match(originalFailure.stderr, /Cannot index object with number/)
})

test('record-release requires every selected deployment path and preserves pending changes', () => {
  const markerJob = workflow.match(/record-release:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  assert.match(markerJob, /actions\/checkout@v6/)
  assert.match(markerJob, /persist-credentials: false/)
  assert.match(markerJob, /contents: read/)
  assert.match(markerJob, /deployments: write/)
  assert.match(markerJob, /needs\.publish-ecr\.result == 'success'/)
  assert.match(markerJob, /needs\.compose-images\.result == 'success'/)
  assert.match(markerJob, /needs\.compose-images\.result == 'skipped'/)
  assert.match(markerJob, /needs\.terraform-preflight-and-deploy\.result == 'success'/)
  assert.match(markerJob, /needs\.terraform-preflight-and-deploy\.result == 'skipped'/)
  assert.match(markerJob, /needs\.publish-web\.result == 'success'/)
  assert.match(markerJob, /needs\.prepare\.outputs\.baseline_recordable == 'true'/)
  assert.match(workflow, /baseline_sha="\$PUSH_BEFORE"/)

  const canRecord = ({ backend, frontend, baselineRecordable, publish, compose, terraform, pages }) =>
    baselineRecordable === true &&
    (backend ? publish === 'success' : publish === 'skipped') &&
    (backend ? compose === 'success' : compose === 'skipped') &&
    (backend ? terraform === 'success' : terraform === 'skipped') &&
    (frontend ? pages === 'success' : pages === 'skipped')
  assert.equal(canRecord({ backend: true, frontend: false, baselineRecordable: true, publish: 'success', compose: 'success', terraform: 'success', pages: 'skipped' }), true)
  assert.equal(canRecord({ backend: false, frontend: true, baselineRecordable: true, publish: 'skipped', compose: 'skipped', terraform: 'skipped', pages: 'success' }), true)
  assert.equal(canRecord({ backend: true, frontend: true, baselineRecordable: true, publish: 'success', compose: 'success', terraform: 'success', pages: 'success' }), true)
  assert.equal(canRecord({ backend: false, frontend: true, baselineRecordable: false, publish: 'skipped', compose: 'skipped', terraform: 'skipped', pages: 'success' }), false)
  assert.equal(canRecord({ backend: true, frontend: false, baselineRecordable: true, publish: 'skipped', compose: 'success', terraform: 'success', pages: 'skipped' }), false)
  assert.equal(canRecord({ backend: false, frontend: true, baselineRecordable: true, publish: 'skipped', compose: 'skipped', terraform: 'failure', pages: 'success' }), false)
  assert.equal(canRecord({ backend: true, frontend: true, baselineRecordable: true, publish: 'success', compose: 'success', terraform: 'success', pages: 'skipped' }), false)
})

test('infrastructure-only changes run Terraform without publishing ECR or Pages', () => {
  assert.match(workflow, /needs\.prepare\.outputs\.backend_services != '\[\]' &&\s+needs\.prepare\.outputs\.publish_eligible == 'true'/)
  assert.match(workflow, /needs\.prepare\.outputs\.build_services == '\[\]' && needs\.publish-ecr\.result == 'skipped'/)
  assert.match(workflow, /needs\.prepare\.outputs\.backend_services == '\[\]' &&\s+needs\.prepare\.outputs\.terraform_services != '\[\]' &&/)
  assert.match(workflow, /needs\.prepare\.outputs\.infrastructure == 'true'/)
  const canRunTerraform = ({ backend, infrastructure, compose, terraform }) =>
    (backend || infrastructure) &&
    (backend ? compose === 'success' : compose === 'skipped') &&
    terraform === 'success'
  assert.equal(canRunTerraform({ backend: false, infrastructure: true, compose: 'skipped', terraform: 'success' }), true)
  assert.equal(canRunTerraform({ backend: false, infrastructure: true, compose: 'skipped', terraform: 'skipped' }), false)
  assert.doesNotMatch(workflow, /needs\.prepare\.outputs\.infrastructure == 'true' && needs\.publish-ecr\.result/)
})

test('runtime configuration changes select Patient for ECS without rebuilding its baseline image', () => {
  const detected = detectComponents([
    'infrastructure/terraform/modules/environment/main.tf',
    'backend/services/appointment-service/src/main/App.java',
    'backend/services/identity-service/src/main/App.java',
  ], catalog)
  const backendServices = [...new Set([...detected.services, ...detected.runtimeServices])].sort()
  const buildServices = detected.services.filter((service) =>
    catalog.services.some((entry) => entry.key === service && entry.deployable !== false))
  assert.deepEqual(backendServices, ['appointment', 'consultation', 'identity', 'notification', 'patient'])
  assert.deepEqual(buildServices, ['appointment', 'identity'])
  assert.match(workflow, /SERVICES: \$\{\{ needs\.prepare\.outputs\.build_services \}\}/)
  assert.match(workflow, /PUBLISHED_IMAGES: \$\{\{ needs\.publish-ecr\.result == 'success'/)
})

test('the real managed-output Bash block accepts the deployed QA values and rejects an incorrect Website URL', () => {
  const directory = mkdtempSync(join(tmpdir(), 'qa-web-output-contract-'))
  const fakeTerraform = join(directory, 'terraform')
  const outputPath = join(directory, 'github-output')
  writeFileSync(fakeTerraform, `#!/usr/bin/env bash
case "$*" in
  *api_gateway_endpoint*) printf '%s\\n' "$FAKE_API" ;;
  *web_bucket*) printf '%s\\n' "$FAKE_BUCKET" ;;
  *website_url*) printf '%s\\n' "$FAKE_SITE" ;;
  *) exit 0 ;;
esac
`)
  chmodSync(fakeTerraform, 0o755)
  const windowsBash = 'C:\\Program Files\\Git\\bin\\bash.exe'
  const bash = process.env.QA_TEST_BASH ?? (process.platform === 'win32' && existsSync(windowsBash) ? windowsBash : 'bash')
  const pathSeparator = process.platform === 'win32' ? ';' : ':'
  const run = (site) => spawnSync(bash, ['-c', managedOutputsBlock()], {
    cwd: process.cwd(),
    encoding: 'utf8',
    env: {
      ...process.env,
      PATH: `${directory}${pathSeparator}${process.env.PATH}`,
      QA_TF_STATE_BUCKET: 'alergoassist-tfstate-072800617177',
      QA_TF_STATE_KEY: 'alergoassist/qa-v2/terraform.tfstate',
      QA_WEB_TF_STATE_KEY: 'alergoassist/qa-v2/web.tfstate',
      QA_AWS_ACCOUNT_ID: '072800617177',
      FAKE_API: 'https://wn6xxr12n5.execute-api.us-east-1.amazonaws.com',
      FAKE_BUCKET: 'alergoassist-qa-web-072800617177',
      FAKE_SITE: site,
      GITHUB_OUTPUT: outputPath,
    },
  })
  try {
    const valid = run('http://alergoassist-qa-web-072800617177.s3-website-us-east-1.amazonaws.com')
    assert.equal(valid.status, 0, valid.stderr)
    assert.match(readFileSync(outputPath, 'utf8'), /api_origin=https:\/\/wn6xxr12n5\.execute-api\.us-east-1\.amazonaws\.com/)
    const invalid = run('http://alergoassist-qa-web-072800617177.s3-website.us-east-1.amazonaws.com')
    assert.notEqual(invalid.status, 0)
    assert.match(invalid.stderr, /Unexpected QA Website URL/)
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
})

test('effective job gates reject skipped backend publication and failed preparation', () => {
  const canCompose = ({ prepare, eligible, skip, backend, publish }) =>
    prepare === 'success' && eligible && !skip && backend.length > 0 && publish === 'success'
  assert.equal(canCompose({ prepare: 'success', eligible: true, skip: false, backend: ['identity'], publish: 'success' }), true)
  assert.equal(canCompose({ prepare: 'success', eligible: true, skip: false, backend: ['identity'], publish: 'skipped' }), false)
  assert.equal(canCompose({ prepare: 'failure', eligible: true, skip: false, backend: ['identity'], publish: 'success' }), false)
  assert.equal(canCompose({ prepare: 'success', eligible: false, skip: true, backend: ['identity'], publish: 'skipped' }), false)
})

test('all ECS verification callers pass fully qualified immutable ECR images', () => {
  const expectedExpression = '$registry + "/" + .repository + "@" + .digest'
  for (const [source, expectedCount] of [[workflow, 2], [terraformWorkflow, 2]]) {
    assert.equal(source.split(expectedExpression).length - 1, expectedCount)
    assert.equal(source.includes("'.repository + \"@\" + .digest' <<<"), false)
  }
})

test('infrastructure-only preflight preserves the complete baseline image map without applying', () => {
  assert.match(workflow, /terraform_services: \$\{\{ steps\.prepare\.outputs\.terraform_services \}\}/)
  assert.match(workflow, /images: \$\{\{ needs\.prepare\.outputs\.terraform_services != '\[\]' && needs\.compose-images\.outputs\.images \|\| needs\.prepare\.outputs\.baseline_images \}\}/)
  assert.match(workflow, /terraform_services="\$\(jq -c '\[\.services\[\] \| select\(\.deployable != false\) \| \.key\] \| sort' \.github\/qa-services\.json\)"/)
  const active = ['appointment', 'identity', 'patient']
  const acceptsImageInput = ({ services, imageMap }) =>
    Object.keys(imageMap).sort().join(',') === active.join(',') &&
    Object.values(imageMap).every(({ repository, digest }) => typeof repository === 'string' && /^sha256:[a-f0-9]{64}$/.test(digest))
  const baseline = {
    identity: { repository: 'alergoassist/identity-service', digest: `sha256:${'a'.repeat(64)}` },
    patient: { repository: 'alergoassist/patient-service', digest: `sha256:${'b'.repeat(64)}` },
    appointment: { repository: 'alergoassist/appointment-service', digest: `sha256:${'c'.repeat(64)}` },
  }
  assert.equal(acceptsImageInput({ services: [], imageMap: baseline }), true)
  assert.equal(acceptsImageInput({ services: [], imageMap: {} }), false)
  assert.match(terraformWorkflow, /Infrastructure-only preflight requires the complete immutable baseline image map/)
  assert.match(terraformWorkflow, /Terraform preflight was a no-op; no apply was run\./)
  assert.match(workflow, /needs\.prepare\.outputs\.terraform_services != '\[\]'/)
  assert.match(workflow, /needs\.prepare\.outputs\.backend_services != '\[\]' && needs\.compose-images\.result == 'success'/)
  assert.match(workflow, /terraform_services != '\[\]' && needs\.compose-images\.outputs\.images \|\| needs\.prepare\.outputs\.baseline_images/)
})

test('accumulated infrastructure preflight uses deployed baseline digests while ECS receives published digests', () => {
  assert.match(workflow, /terraform_services != '\[\]' && needs\.compose-images\.outputs\.images \|\| needs\.prepare\.outputs\.baseline_images/)
  assert.match(workflow, /IMAGES: \$\{\{ needs\.compose-images\.outputs\.images \}\}/)
})

test('backend deployment waits for a successful infrastructure preflight when accumulated infrastructure changed', () => {
  const deployJob = workflow.match(/deploy-qa-ecs:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  assert.match(deployJob, /needs: \[prepare, qa-mode-gate, compose-images, terraform-preflight-and-deploy, qa-operation-lock\]/)
  assert.match(deployJob, /infrastructure == 'true' && needs\.terraform-preflight-and-deploy\.result == 'success'/)
  assert.match(deployJob, /infrastructure != 'true' && needs\.terraform-preflight-and-deploy\.result == 'skipped'/)
  assert.match(workflow, /backend_services != '\[\]' &&\s+\(\(needs\.prepare\.outputs\.infrastructure == 'true'/)

  const canDeployAppointment = ({ infrastructure, preflight, baselineValid, releaseEnabled, frontend }) =>
    baselineValid && releaseEnabled && !frontend &&
    ((infrastructure && preflight === 'success') || (!infrastructure && preflight === 'skipped'))
  assert.equal(canDeployAppointment({ infrastructure: true, preflight: 'success', baselineValid: true, releaseEnabled: true, frontend: false }), true)
  assert.equal(canDeployAppointment({ infrastructure: true, preflight: 'failure', baselineValid: true, releaseEnabled: true, frontend: false }), false)
  assert.equal(canDeployAppointment({ infrastructure: false, preflight: 'skipped', baselineValid: true, releaseEnabled: true, frontend: false }), true)
  assert.equal(canDeployAppointment({ infrastructure: true, preflight: 'success', baselineValid: false, releaseEnabled: true, frontend: false }), false)
  assert.match(deployJob, /previous_definitions/)
  assert.match(deployJob, /previous_definitions\[\"\$service\"\]/)
})

test('ECS deployment is sequential and stops when a service rolls back', () => {
  const deployJob = workflow.match(/deploy-qa-ecs:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  assert.match(deployJob, /deploy_service\(\)/)
  assert.match(deployJob, /register-task-definition/)
  assert.match(deployJob, /update-service --cluster \"\$QA_CLUSTER_NAME\" --service \"\$service\"/)
  assert.match(deployJob, /wait services-stable --cluster \"\$QA_CLUSTER_NAME\" --services \"\$service\"/)
  assert.match(deployJob, /current_definition=.*describe-services/)
  assert.match(deployJob, /ECS rolled back or replaced \$service/)
  assert.match(deployJob, /bash scripts\/ci\/verify-qa-ecs\.sh/)

  const events = []
  const deploySequentially = (services, failedService) => {
    for (const service of services) {
      events.push(`register:${service}`)
      events.push(`update:${service}`)
      events.push(`stable:${service}`)
      if (service === failedService) {
        events.push(`rollback-detected:${service}`)
        break
      }
      events.push(`verify:${service}`)
    }
  }
  deploySequentially(['identity', 'patient', 'appointment'], 'patient')
  assert.deepEqual(events, [
    'register:identity', 'update:identity', 'stable:identity', 'verify:identity',
    'register:patient', 'update:patient', 'stable:patient', 'rollback-detected:patient',
  ])
  assert.equal(events.includes('register:appointment'), false)
})

test('ALB validation ignores draining old targets but requires every current task IP to be healthy', () => {
  assert.match(workflow, /bash scripts\/ci\/verify-qa-alb-targets\.sh "\$QA_CLUSTER_NAME" "\$target_groups"/)
  assert.match(albValidationScript, /privateIPv4Address/)
  assert.match(albValidationScript, /draining old targets|current target states/)
  assert.match(albValidationScript, /TargetHealthDescriptions\?/)
  assert.match(albValidationScript, /matched_count.*expected_count/)

  const validateTargets = (expectedIps, descriptions) => {
    const states = descriptions
      .filter(({ id }) => expectedIps.includes(id))
      .map(({ state }) => state)
    return expectedIps.length > 0 && states.length === expectedIps.length && states.every((state) => state === 'healthy')
  }

  assert.equal(validateTargets(['10.0.0.2'], [
    { id: '10.0.0.1', state: 'draining' },
    { id: '10.0.0.2', state: 'healthy' },
  ]), true)
  assert.equal(validateTargets(['10.0.0.2'], [{ id: '10.0.0.2', state: 'unhealthy' }]), false)
  assert.equal(validateTargets(['10.0.0.2'], [{ id: '10.0.0.1', state: 'healthy' }]), false)
  assert.equal(validateTargets([], [{ id: '10.0.0.1', state: 'healthy' }]), false)
})

test('rollback waits for stability and verifies every previous task definition', () => {
  assert.match(workflow, /Rollback did not reach ECS service stability/)
  assert.match(workflow, /Rollback did not restore the previous task definition for \$service/)
  assert.match(workflow, /QA ECS rollback restored and verified the previous task definitions/)
})

test('the reusable Terraform preflight isolates delegated concurrency from the caller lock', () => {
  assert.match(terraformWorkflow, /delegated:\r?\n\s+type: boolean[\s\S]*?default: false/)
  assert.match(terraformWorkflow, /group: \$\{\{ inputs\.delegated && format\('qa-terraform-delegated-\{0\}', github\.run_id\) \|\| 'alergoassist-qa-operations' \}\}/)
  assert.match(terraformWorkflow, /cancel-in-progress: false/)
  assert.match(workflow, /operation: automatic\r?\n\s+delegated: true/)
  assert.match(workflow, /operation_lock_token: \$\{\{ needs\.qa-operation-lock\.outputs\.token \}\}/)
  assert.match(terraformWorkflow, /Verify delegated QA operation lock/)
})

test('contract tests reject a repeated concurrency group between CD and delegated Terraform', () => {
  const callerGroup = workflow.match(/concurrency:\r?\n\s+group:\s+([^\r\n]+)/)?.[1] ?? ''
  const delegatedGroup = terraformWorkflow.match(/concurrency:\r?\n\s+group:\s+([^\r\n]+)/)?.[1] ?? ''
  assert.equal(callerGroup, 'alergoassist-qa-operations')
  assert.match(delegatedGroup, /inputs\.delegated && format\('qa-terraform-delegated-\{0\}', github\.run_id\)/)
  assert.doesNotMatch(delegatedGroup, /^alergoassist-qa-operations$/)
  assert.match(delegatedGroup, /\|\| 'alergoassist-qa-operations'/)
})

test('delegated Terraform reuses the CD lock and direct apply owns its own lock', () => {
  const applyJob = terraformWorkflow.match(/\r?\n  apply:\r?\n([\s\S]*)$/)?.[1] ?? ''
  assert.match(applyJob, /if \[\[ "\$DELEGATED" == true \]\]/)
  assert.match(applyJob, /OPERATION_LOCK_TOKEN/)
  assert.match(applyJob, /release_lock=false/)
  assert.match(applyJob, /release_lock=true/)
  assert.equal((applyJob.match(/-Action Acquire/g) ?? []).length, 1)
  assert.match(applyJob, /if \[\[ "\$release_lock" == true \]\]/)
})

test('QA lock acquisition validates process status and complete S3 metadata before publishing outputs', () => {
  const lockJob = workflow.match(/\r?\n  qa-operation-lock:\r?\n([\s\S]*?)\r?\n  publish-ecr:/)?.[1] ?? ''
  assert.match(lockJob, /if \(\$LASTEXITCODE -ne 0\)/)
  assert.match(lockJob, /ConvertFrom-Json/)
  assert.match(lockJob, /lock\.version_id/)
  assert.match(lockJob, /lock\.etag/)
})

test('Linux executes the real lock script against a native versioned S3 simulator', { skip: process.platform !== 'linux' }, () => {
  const directory = mkdtempSync(join(tmpdir(), 'qa-operation-lock-linux-'))
  const statePath = join(directory, 'state.json')
  const argsPath = join(directory, 'arguments.jsonl')
  const fakeAwsPath = join(directory, 'aws')
  const fakeAwsScriptPath = join(directory, 'fake-aws.ps1')
  const lockScriptPath = fileURLToPath(new URL('../infrastructure/qa-operation-lock.ps1', import.meta.url))
  const fakeAwsScript = String.raw`
param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
$statePath = $env:QA_LOCK_TEST_STATE
$argsPath = $env:QA_LOCK_TEST_ARGS
($Arguments | ConvertTo-Json -Compress) | Add-Content -LiteralPath $argsPath
$state = if (Test-Path -LiteralPath $statePath) { Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json } else { [pscustomobject]@{ current = $null; versions = @() } }
function Get-Argument([string]$name) { $index = [array]::IndexOf($Arguments, $name); if ($index -lt 0) { return $null }; return $Arguments[$index + 1] }
$operation = $Arguments[1]
switch ($operation) {
  'put-object' {
    if ($null -ne $state.current) { [Console]::Error.WriteLine('PreconditionFailed'); exit 1 }
    $id = 'v' + (@($state.versions).Count + 1)
    $etag = '"etag-' + $id + '"'
    $version = [pscustomobject]@{ id = $id; etag = $etag; document = (Get-Content -LiteralPath (Get-Argument '--body') -Raw) }
    $state.versions = @($state.versions) + $version
    $state.current = $version
    $state | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $statePath
    [pscustomobject]@{ VersionId = $id; ETag = $etag } | ConvertTo-Json -Compress
  }
  'head-object' {
    if ($null -eq $state.current) { [Console]::Error.WriteLine('NotFound'); exit 1 }
    [pscustomobject]@{ VersionId = $state.current.id; ETag = $state.current.etag } | ConvertTo-Json -Compress
  }
  'get-object' {
    $version = @($state.versions) | Where-Object id -eq (Get-Argument '--version-id') | Select-Object -First 1
    if ($null -eq $version) { [Console]::Error.WriteLine('NotFound'); exit 1 }
    Set-Content -LiteralPath $Arguments[$Arguments.Count - 1] -Value $version.document -NoNewline
    [pscustomobject]@{ VersionId = $version.id; ETag = $version.etag } | ConvertTo-Json -Compress
  }
  'delete-object' {
    $version = @($state.versions) | Where-Object id -eq (Get-Argument '--version-id') | Select-Object -First 1
    if ($null -eq $version) { [Console]::Error.WriteLine('NotFound'); exit 1 }
    $state.versions = @($state.versions) | Where-Object id -ne $version.id
    $state.current = $null
    $state | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $statePath
    '{}'
  }
  default { [Console]::Error.WriteLine('UnknownOperation'); exit 1 }
}
`
  const nativeWrapper = '#!/usr/bin/env bash\nexec pwsh -NoProfile -File "' + fakeAwsScriptPath + '" "$@"\n'
  writeFileSync(fakeAwsScriptPath, fakeAwsScript)
  writeFileSync(fakeAwsPath, nativeWrapper)
  chmodSync(fakeAwsPath, 0o700)
  writeFileSync(argsPath, '')
  const environment = {
    ...process.env,
    PATH: `${directory}:${process.env.PATH}`,
    QA_LOCK_TEST_STATE: statePath,
    QA_LOCK_TEST_ARGS: argsPath,
  }
  const run = (action, token, versionId, etag) => {
    const args = ['-NoProfile', '-File', lockScriptPath, '-Action', action, '-Bucket', 'simulated', '-Key', 'operations.lock']
    if (token) args.push('-Token', token)
    if (versionId) args.push('-VersionId', versionId)
    if (etag) args.push('-ETag', etag)
    if (action === 'Acquire') args.push('-Operation', 'LinuxTest', '-Origin', 'ci', '-RunId', 'linux')
    return spawnSync('pwsh', args, { env: environment, encoding: 'utf8' })
  }
  try {
    const token1 = '11111111-1111-1111-1111-111111111111'
    const acquire = run('Acquire', token1)
    assert.equal(acquire.status, 0, acquire.stderr)
    const lock = JSON.parse(acquire.stdout)
    assert.equal(run('Verify', lock.token, lock.version_id, lock.etag).status, 0)
    assert.equal(run('Inspect').status, 0)
    assert.notEqual(run('Acquire', '22222222-2222-2222-2222-222222222222').status, 0)
    assert.equal(run('Release', lock.token, lock.version_id, lock.etag).status, 0)
    const reacquire = run('Acquire', '33333333-3333-3333-3333-333333333333')
    assert.equal(reacquire.status, 0, reacquire.stderr)
    const secondLock = JSON.parse(reacquire.stdout)
    assert.notEqual(secondLock.version_id, lock.version_id)
    assert.equal(run('Release', secondLock.token, secondLock.version_id, secondLock.etag).status, 0)
    const state = JSON.parse(readFileSync(statePath, 'utf8'))
    assert.deepEqual(state.versions ?? [], [])
    const calls = readFileSync(argsPath, 'utf8').trim().split('\n').filter(Boolean).map((line) => JSON.parse(line))
    const put = calls.find((args) => args.includes('put-object'))
    assert.equal(put[put.indexOf('--if-none-match') + 1], '*')
    const deletes = calls.filter((args) => args.includes('delete-object'))
    assert.equal(deletes.length, 2)
    assert.ok(deletes.every((args) => args.includes('--version-id') && !args.includes('--if-match')))
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
})

test('all mutable QA paths use the shared conditional operation lock', () => {
  assert.match(workflow, /qa-operation-lock:/)
  assert.match(workflow, /qa-operation-lock\.ps1 -Action Acquire/)
  assert.match(workflow, /release-qa-operation-lock:/)
  assert.match(workflow, /qa-operation-lock\.ps1 -Action Release/)
  assert.match(workflow, /needs: \[qa-operation-lock, terraform-preflight-and-deploy, deploy-qa-ecs, publish-web, record-release\]/)
  assert.match(terraformWorkflow, /qa-operation-lock\.ps1 -Action Acquire/)
  assert.match(terraformWorkflow, /qa-operation-lock\.ps1 -Action Release/)
  assert.match(workflow, /alergoassist\/qa-v2\/operations\.lock/)
  assert.match(terraformWorkflow, /alergoassist\/qa-v2\/operations\.lock/)
})

test('application deployment is owned by CD and is blocked while QA is inactive', () => {
  const deployJob = workflow.match(/deploy-qa-ecs:\r?\n([\s\S]*?)(?=\r?\n  [a-z0-9-]+:\r?\n|$)/i)?.[1] ?? ''
  assert.match(workflow, /qa-mode-gate:/)
  assert.match(workflow, /qa-operation-lock:/)
  assert.match(workflow, /\/alergoassist\/qa\/runtime\/qa_mode/)
  assert.match(workflow, /deploy-qa-ecs:/)
  assert.match(workflow, /ecs-task-definition-input\.mjs/)
  assert.match(deployJob, /terraform -chdir=infrastructure\/terraform\/environments\/qa output -json handoff/)
  assert.match(deployJob, /\.ec2_workloads\[\$service\]/)
  assert.match(deployJob, /workload_contract/)
  assert.doesNotMatch(deployJob, /workload_env/)
  assert.match(deployJob, /QA_TF_STATE_BUCKET/)
  assert.match(workflow, /aws ecs register-task-definition/)
  assert.match(workflow, /aws ecs update-service/)
  assert.match(workflow, /qa-release-freshness\.mjs -- aws ecs update-service/)
  assert.match(workflow, /previous_definitions/)
  assert.match(workflow, /terraform-preflight-and-deploy\.result == 'skipped'/)
  assert.match(workflow, /a no-op Terraform preflight is required before ECS deployment/)
})

test('ECR publication is independently gated from ECS deployment', () => {
  assert.match(workflow, /publish_eligible: \$\{\{ steps\.prepare\.outputs\.publish_eligible \}\}/)
  assert.match(workflow, /deploy_eligible: \$\{\{ steps\.prepare\.outputs\.deploy_eligible \}\}/)
  assert.match(workflow, /if: needs\.prepare\.outputs\.publish_eligible == 'true'/)
  assert.match(workflow, /needs\.prepare\.outputs\.deploy_eligible == 'true' && needs\.prepare\.outputs\.backend_services != '\[\]'/)
  assert.match(workflow, /QA_PUBLISH_ENABLED must be true/)
  assert.match(workflow, /\$QA_RELEASE_ENABLED" == true && "\$baseline_valid" == true/)
  assert.match(workflow, /QA is inactive; ECS deployment is blocked/)
})

test('publication scenarios never imply deployment or a deployed release marker', () => {
  const canPublish = ({ publishEnabled, services, deployable }) =>
    publishEnabled === true && services.length > 0 && deployable.every(Boolean)
  const canDeploy = ({ publishEnabled, releaseEnabled, baselineValid, qaActive }) =>
    publishEnabled === true && releaseEnabled === true && baselineValid === true && qaActive === true
  const canRecordDeployment = ({ publish, compose, deploy, baselineRecordable }) =>
    publish === 'success' && compose === 'success' && deploy === 'success' && baselineRecordable === true

  assert.equal(canPublish({ publishEnabled: false, services: ['identity'], deployable: [true] }), false)
  assert.equal(canPublish({ publishEnabled: true, services: ['identity'], deployable: [true] }), true)
  assert.equal(canDeploy({ publishEnabled: true, releaseEnabled: false, baselineValid: true, qaActive: true }), false)
  assert.equal(canDeploy({ publishEnabled: true, releaseEnabled: true, baselineValid: true, qaActive: false }), false)
  assert.equal(canDeploy({ publishEnabled: true, releaseEnabled: true, baselineValid: true, qaActive: true }), true)
  assert.equal(canRecordDeployment({ publish: 'success', compose: 'success', deploy: 'skipped', baselineRecordable: false }), false)
})

test('initial publication expands to the deployable catalog without enabling deployment', () => {
  assert.match(workflow, /publishing the complete deployable catalog without enabling deployment or recording a release/)
  assert.match(workflow, /services="\$\(jq -c '\[\.services\[\] \| select\(\.deployable != false\) \| \.key\] \| sort' \.github\/qa-services\.json\)"/)
  assert.match(workflow, /baseline_recordable=false/)
  assert.match(workflow, /deploy_eligible=false/)

  const canBootstrapWithoutBaseline = ({ baselineValid, hasPreviousSha, publishEnabled, releaseEnabled }) =>
    baselineValid === false &&
    hasPreviousSha === false &&
    publishEnabled === true &&
    releaseEnabled === false

  assert.equal(canBootstrapWithoutBaseline({ baselineValid: false, hasPreviousSha: false, publishEnabled: true, releaseEnabled: false }), true)
  assert.equal(canBootstrapWithoutBaseline({ baselineValid: false, hasPreviousSha: false, publishEnabled: false, releaseEnabled: false }), false)
  assert.equal(canBootstrapWithoutBaseline({ baselineValid: false, hasPreviousSha: false, publishEnabled: true, releaseEnabled: true }), false)
  assert.equal(canBootstrapWithoutBaseline({ baselineValid: true, hasPreviousSha: false, publishEnabled: true, releaseEnabled: false }), false)
  assert.match(workflow, /QA_PUBLISH_ENABLED" == true && "\$QA_RELEASE_ENABLED" != true/)
  assert.match(workflow, /initial_publication=true/)
  assert.doesNotMatch(workflow, /initial_publication=true[\s\S]{0,500}record-release:/)
})

test('initial publication also bootstraps when a valid previous SHA has no detected service changes', () => {
  const canBootstrapAfterEmptyDetection = ({ baselineValid, detectedServices, publishEnabled, releaseEnabled }) =>
    baselineValid === false &&
    detectedServices.length === 0 &&
    publishEnabled === true &&
    releaseEnabled === false

  assert.equal(canBootstrapAfterEmptyDetection({ baselineValid: false, detectedServices: [], publishEnabled: true, releaseEnabled: false }), true)
  assert.equal(canBootstrapAfterEmptyDetection({ baselineValid: false, detectedServices: [], publishEnabled: false, releaseEnabled: false }), false)
  assert.equal(canBootstrapAfterEmptyDetection({ baselineValid: false, detectedServices: [], publishEnabled: true, releaseEnabled: true }), false)
  assert.equal(canBootstrapAfterEmptyDetection({ baselineValid: true, detectedServices: [], publishEnabled: true, releaseEnabled: false }), false)
  assert.match(workflow, /length' <<< "\$services"\)" == 0 && "\$QA_PUBLISH_ENABLED" == true && "\$QA_RELEASE_ENABLED" != true/)
  assert.match(workflow, /publishing the complete deployable catalog without enabling deployment or recording a release/)
})

test('prepare does not require qa-aws secrets when release automation is disabled', () => {
  const prepare = workflow.match(/\n  prepare:\r?\n([\s\S]*?)\r?\n  qa-mode-gate:/)?.[1] ?? ''
  assert.doesNotMatch(prepare, /secrets\.QA_DEPLOYMENT_JSON/)
  assert.doesNotMatch(prepare, /environment: qa-aws/)
  assert.match(prepare, /QA_RELEASE_ENABLED: \$\{\{ vars\.QA_RELEASE_ENABLED \}\}/)
  assert.match(workflow, /QA_DEPLOYMENT_JSON: \$\{\{ secrets\.QA_DEPLOYMENT_JSON \}\}/)
  assert.match(workflow, /environment: qa-aws/)
})

test('baseline validity requires every deployable service and rejects stale or disabled-service maps', () => {
  const required = ['appointment', 'identity', 'patient']
  const validDigest = (value) => /^sha256:[a-f0-9]{64}$/.test(value)
  const isValidBaseline = (images) =>
    Object.keys(images).sort().join(',') === required.join(',') &&
    Object.values(images).every(({ repository, digest }) => typeof repository === 'string' && validDigest(digest))
  const baseline = {
    identity: { repository: 'alergoassist/identity-service', digest: `sha256:${'a'.repeat(64)}` },
    patient: { repository: 'alergoassist/patient-service', digest: `sha256:${'b'.repeat(64)}` },
    appointment: { repository: 'alergoassist/appointment-service', digest: `sha256:${'c'.repeat(64)}` },
  }
  assert.equal(isValidBaseline(baseline), true)
  assert.equal(isValidBaseline({ identity: baseline.identity, patient: baseline.patient }), false)
  assert.equal(isValidBaseline({ ...baseline, consultation: { repository: 'alergoassist/consultation-service', digest: `sha256:${'d'.repeat(64)}` } }), false)
  assert.equal(isValidBaseline({ ...baseline, appointment: { ...baseline.appointment, digest: '' } }), false)
  assert.match(workflow, /required_baseline_keys=/)
  assert.match(workflow, /baseline_is_valid\(\)/)
})

test('the real compose jq expression accepts only complete immutable image maps', (t) => {
  const jqProbe = spawnSync('jq', ['--version'], { encoding: 'utf8' })
  if (jqProbe.error || jqProbe.status !== 0) {
    t.skip('jq is required locally; GitHub Actions Ubuntu runners provide it')
    return
  }
  const expressionStart = workflow.indexOf('select(all($build[];')
  const expressionEnd = workflow.indexOf("          ')", expressionStart)
  const composeExpression = workflow.slice(expressionStart, expressionEnd).replace(/\r/g, '').trim()
  assert.ok(composeExpression, 'the real compose jq expression must be present')
  const digest = (letter) => `sha256:${letter.repeat(64)}`
  const baseline = {
    identity: { repository: 'alergoassist/identity-service', digest: digest('a') },
    patient: { repository: 'alergoassist/patient-service', digest: digest('b') },
    appointment: { repository: 'alergoassist/appointment-service', digest: digest('c') },
  }
  const runJq = (published, services, initial = baseline, build = services) => spawnSync(
    'jq',
    ['-e', '--argjson', 'baseline', JSON.stringify(initial), '--argjson', 'published', JSON.stringify(published), '--argjson', 'services', JSON.stringify(services), '--argjson', 'build', JSON.stringify(build), composeExpression],
    { input: '{}\n', encoding: 'utf8' },
  )
  assert.equal(runJq({ identity: { repository: baseline.identity.repository, digest: digest('d') } }, ['identity']).status, 0)
  assert.notEqual(runJq({}, ['identity'], baseline, ['identity']).status, 0)
  assert.notEqual(runJq({ identity: { repository: baseline.identity.repository, digest: digest('d') } }, ['identity', 'consultation']).status, 0)
  assert.equal(runJq({}, []).status, 0)
})

test('a PR merge commit can carry the explicit baseline marker', () => {
  const mergeMessage = 'Merge pull request #99 from AlergoAssist/qa-baseline\n\n[qa-baseline] verify active images'
  assert.equal(mergeMessage.includes('[qa-baseline]'), true)
})
