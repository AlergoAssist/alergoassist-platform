# Implementation status

## Implemented

- Terraform roots for Shared, QA, PROD, QA releases and QA web remain separate.
- Network and security modules are extracted with state-address `moved` blocks.
- `app-cluster` contains ECS cluster, Launch Template, ASG, Capacity Provider and independent EC2 services.
- QA/PROD capacity contracts, QA active/inactive behavior and Fargate alternative exist.
- IAM roles are separated in the EC2 task contract.
- Explicit DNS, database, service, AD, endpoint and optional NAT egress rules are defined.
- Conditional QA NAT resources are prepared but disabled by default.
- The database module now accepts allocated storage and backup retention inputs and exposes a non-secret logical database contract.
- QA is guarded to use one physically shared RDS instance with logical database and role names per enabled service.
- PROD may use logical or physical isolation and independently configured storage, retention and Multi-AZ settings; no PROD resources are provisioned.
- RDS remains private, encrypted, TLS-enforced, deletion-protected and backed up; QA inactive does not remove the database resource.
- A private Bastion-operated PostgreSQL bootstrap script reconciles service roles, databases, ownership, schema grants and cross-service membership revokes without adding AWS resources.
- QA RDS stop/start commands and the seven-day automatic restart behavior are documented.
- ALB and API Gateway responsibilities are extracted into dedicated `load-balancer` and `api-gateway` modules with state-preserving `moved` blocks.
- The normal API Gateway path uses the internal ALB through one VPC Link; the legacy NLB path remains conditional for private discovery only.
- QA inactive removes ALB resources while preserving persistent data and environment state.
- The existing QA release bucket now exposes private storage prefixes for Web ingress material, artifacts and backups with configurable lifecycle retention.
- `web-hosting` keeps the existing CloudFront path but requires explicit `enable_cloudfront = true`; the default creates no CloudFront edge resources.
- `parameters` publishes non-sensitive network, security, ECS, ASG, ALB, API Gateway and RDS references under environment-scoped SSM paths.
- The integrated Terraform suite passed offline after phases 2.1 through 2.7; no AWS resources were contacted or changed.
- Turborepo workspace metadata is integrated locally with the existing frontend and four backend service packages; the QA service catalog remains the only service catalog.
- CI now derives affected services and frontend execution from the single catalog, installs the root workspace lockfile, and invokes Maven verification through Turborepo for selected backend services.
- `frontend/package-lock.json` was removed after all workflow consumers were migrated to the root lockfile; Newman keeps its independent functional-test lockfile.

## Validated offline

- Previous Phase 2.3 result: 46 Terraform tests passed.
- Phase 2.3.1 affected suites: `app-cluster` 4 passed and `environment` 29 passed.
- Root `terraform validate` passed for QA, PROD, QA releases, QA web and Shared after the current changes.
- `terraform fmt -check -recursive` and `git diff --check` passed after the current changes.
- Database module tests cover QA one-instance logical placement and PROD physical placement with independent capacity inputs.
- Environment tests cover the extracted ALB/API Gateway resources, the optional NLB compatibility path and QA inactive ALB removal.
- Web-hosting and QA release tests cover the CloudFront opt-in and private versioned storage lifecycle contract.
- `parameters` tests cover enabled-only publication, and the affected `environment` suite passes with QA inactive/resource absence behavior preserved.
- Final Phase 2.8 validation: 52 Terraform tests passed and 0 failed across all test-bearing modules; all five roots validated with `-backend=false`.
- Phase 3.2 local validation: root `npm ci` installed 313 packages, `npm run graph` detected five workspaces, Lightning CSS loaded on Linux x64, the frontend build passed, and the Identity Maven build passed through Turbo.
- Phase 4.1 affected validation: catalog/workflow tests passed 38/38 with 2 local `jq`-dependent cases skipped, `actionlint` passed all workflows, root `npm ci` passed with an isolated temporary cache, Turbo graph passed, and the selective Identity build passed.
- Phase 5.5.1 offline focused validation: `environment` passed 32 simulated-provider runs, `app-cluster` passed 4 and `database` passed 2. These suites cover the affected ECS, endpoint, security-group and database contracts.

These results use mocked providers and backend-disabled local initialization. They do not prove AWS behavior.

## Deployed and validated in AWS

- The QA network base was applied in account `072800617177` with `runtime = "none"` and `qa_mode = "inactive"`: 29 resources added, 0 changed and 0 destroyed.
- The QA state uses the independent versioned and encrypted S3 backend. The post-correction consistency plan returned `No changes` with exit code 0; the 29 resources remain intact.
- No additional AWS operation was performed during the Phase 5.5.1 local correction.
- QA RDS PostgreSQL bootstrap was executed successfully twice through the approved Bastion path. The four logical databases (`identity_db`, `patient_db`, `appointment_db` and `consultation_db`) have exclusive owners, and the post-second-run validation passed 16/16 connection checks with exit code 0.
- The four service roles retain the required administrative membership options (`ADMIN=true`, `SET=true`, `INHERIT=false`) only for `alergo_admin`; cross-service memberships are absent. Own connections succeeded and all twelve cross-service connections were rejected by PostgreSQL permissions.

## Not deployed

- ECS workloads, ALB, NAT and API Gateway runtime resources were not activated by the base deployment. RDS is provisioned for QA, but the application runtime remains inactive.
- NAT, EIP, Internet Gateway and public NAT subnet are only conditional Terraform resources.
- ECS private control-plane endpoints `ecs`, `ecs-agent` and `ecs-telemetry` were not added automatically.
- PostgreSQL bootstrap execution and validation against QA RDS are complete. Further load-capacity validation is still pending.
- No RDS stop/restart operation was executed; Terraform cannot safely model an in-place stop without an approved external scheduler/operator.

## Pending

- Validate the approved ECS AMI, Academy IAM permissions, ECS Agent registration and task execution roles in AWS.
- Confirm whether QA external service calls require the NAT profile.
- Confirm ENI density and practical CPU/memory capacity for the selected instance type.
- Confirm the complete professor rubric and submission requirements.
- Validate RDS behavior under representative application load, including Flyway execution and resource capacity.
- Execute and observe the QA RDS stop/restart runbook in an approved AWS window.
- Validate the S3 upload/read lifecycle and CloudFront HTTPS edge in AWS after an approved frontend migration design.
- Preserve Cloudflare Pages until a replacement for Pages Functions proves HTTPS, cookies, JWT, CSRF, CORS and gRPC-Web compatibility.
- Validate the updated CI/CD contracts against the exported parameter names and keep service deployment separate from the Terraform lifecycle in an approved AWS environment.
- Turborepo service catalog integration, per-service CI/CD ownership transfer and deployment orchestration remain pending contracts; the existing catalog and workflows were preserved.
- The PR #49 backend failure was a Testcontainers registry authentication failure (`testcontainers/ryuk:0.14.0`, HTTP 401); repository Docker Hub credentials exist and CI now authenticates with them before backend verification. Ryuk and security controls remain enabled. The PR frontend failure was a missing Linux Lightning CSS native module.
- CI consumers now use the root lockfile; the separate frontend lockfile has been removed, while Newman retains its independent lockfile by design.
- Testcontainers Ryuk has a credentialed CI path; hosted-runner confirmation remains pending because no remote CI run was started in this phase.
- CD remains structurally separated: ECR publication, ECS application deployment, Terraform infrastructure changes and release recording consume the catalog and approved SSM contracts without making Turborepo the owner of infrastructure state.

## Phase 4.2 status

- QA CD uses the single service catalog, publishes only selected backend images, validates immutable digests, and keeps concurrency, CI, QA enablement and ECS stability gates.
- QA and Shared account checks are parameterized through protected GitHub variables; the obsolete QA account identifier is no longer embedded in CD workflows or the ECS plan validator.
- QA cluster discovery uses `/alergoassist/qa/ecs/cluster_name` from SSM and validates its shape before ECS operations.
- No PROD deployment workflow was enabled. Same-digest promotion, independent ECS task-definition ownership, and rollback observation in AWS remain pending design approval and real-environment validation.
- `cd-prod.yml` remains fail-closed/disabled; no image publication, deployment or AWS access was performed in this phase.

## Phase 4.2.1 status

- Terraform ignores only the active ECS service task-definition revision. EC2 `desired_count` remains Terraform-managed for QA inactive/reactivation; Fargate retains its existing desired-count ignore because Application Auto Scaling owns that value.
- QA CD has a separate `qa-mode-gate`, registers immutable task-definition revisions from the active definition, updates ECS directly, waits for service stability and ALB target health when the ALB contract exists, and rolls back updated services to their captured revisions on failure.
- QA application publication is blocked before ECR access when `/alergoassist/qa/runtime/qa_mode` is not `active`. The parameter is non-sensitive and emitted by Terraform for QA.
- QA CD and Terraform use stable, separate concurrency groups. The freshness guard protects register, update, wait and rollback operations against a newer QA head.
- `cd-prod.yml` contains a disabled same-digest ECR promotion contract. It validates a successful QA release marker and main ancestry, transfers manifests across accounts, requires immutable target repositories and compares source/destination digests. It does not update PROD ECS.
- Consultation remains excluded by the catalog and PROD promotion validation.

## Phase 4.4 status

- `release-please` is the sole release tool. `release-please-config.json` and `.release-please-manifest.json` define the root `0.1.0` Node package and Conventional Commit release behavior.
- `.github/workflows/release-please.yml` runs only on `main`, on a quincenal calendar approximation (days 1 and 15) or manual approval, and creates a reviewable release PR before official tags/changelog updates.
- `.github/workflows/release-provenance.yml` runs only after a published release, matches the official tag to a successful ancestor QA baseline, validates immutable digests and stores a small JSON provenance artifact. It does not build, publish to AWS or upload heavy binaries to GitHub Releases.
- QA remains SHA/digest-based and does not generate official SemVer releases. Existing JAR, APK, desktop and S3 contracts remain unchanged.
- QA CD and direct Terraform now share `alergoassist-qa-operations` with `cancel-in-progress: false`; the reusable Terraform call uses a delegated group to avoid self-deadlock while the parent CD lock remains active.

Phase 4.2.1 was validated offline with 58 affected Node contract tests, `actionlint` over all workflow files, `terraform fmt -check -recursive`, QA-root `terraform validate` and `git diff --check`. Its first direct module-test attempt exposed the existing local initialization issue `unknown provider registry.terraform.io/hashicorp/aws`; Phase 4.2.2 resolved it using the temporary-module mechanism below. No remote backend or AWS access was used.

Phase 4.2.2 reused the Phase 2.8 temporary-module mechanism with the QA lockfile: `environment` passed 32 simulated-provider runs and `app-cluster` passed 4. The app-cluster recheck after the desired-count correction passed 4/4. No provider version or repository lockfile was changed.

## CI/CD compatibility

GitHub Actions now consume the root lockfile, the catalog and protected account variables. QA CD passes immutable image digests through its guarded ECS path; Terraform is reserved for infrastructure changes. PROD promotion is prepared but disabled, and AWS authentication, rollback observation and task-definition ownership still require real-environment validation.

SemVer/release validation is offline only: release workflow contracts, branch gates, provenance checks and concurrency contracts are covered by `release-contract.test.mjs`. No release PR, tag, GitHub Release or AWS publication was created.

## Phase 4.5.1 status

- The Testcontainers/Ryuk HTTP 401 cause was an authentication gap at the CI runner boundary: repository secrets `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` existed, but CI did not execute Docker Hub login before Maven/Testcontainers verification.
- CI now logs into `docker.io` using `--password-stdin` before the affected backend tests. Ryuk, Testcontainers and security controls remain enabled; no secret value is logged or stored in the repository.
- The two previously skipped `jq`-dependent `cd-qa-bootstrap` tests now pass locally after making the installed `jq` executable visible to the Node test process: 21/21 passed.
- Release, CD, Terraform and CI contracts remain coherent: official releases are main-only, QA uses SHA/digests, PROD remains disabled, and the common QA operation lock is non-cancelling.
- No remote CI run was started. Hosted-runner confirmation of Docker Hub authentication remains the only validation pending for this correction.

## Runtime image migration status

- Implemented: Identity, Patient, Appointment and Consultation runtime stages now use the pinned official Eclipse Temurin Java 21 Jammy amd64 digest and retain non-root UID/GID 10001, health checks, entrypoints and `ci`/`packaged` targets.
- Validated locally: Docker Desktop builds completed for all four images; Trivy with the CI HIGH/CRITICAL policy reported 0 HIGH and 0 CRITICAL for each image; `git diff --check` passed.
- Pending: validate images in CI/Linux and observe runtime behavior in an approved environment. No image was published or deployed.
- Known blocker: Consultation's Windows Maven protobuf generation failed with the existing plugin path error after two attempts. Its Docker packaged build succeeded; Linux CI remains the appropriate confirmation path.
