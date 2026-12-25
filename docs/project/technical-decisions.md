# Technical decisions

## Confirmed decisions

| Decision | Rationale | Status |
| --- | --- | --- |
| Keep ECS on EC2 | Approved runtime target with one shared ASG and Capacity Provider | Implemented offline |
| Keep `awsvpc` | Preserves task SGs, private IPs, Cloud Map and existing ALB IP targets | Implemented offline; AWS capacity pending |
| Keep one internal ALB and private DNS aliases | Cloud Map creation is blocked by AWS Academy; ALB IP target groups plus private Route 53 aliases preserve the approved service names without fixed task IPs | Implemented and validated in QA |
| QA ECS root volume exception | AWS Academy denied the KMS operation required by the default `alias/aws/ebs` path during host launch; QA sets `root_volume_encrypted = false` only for ephemeral ECS host disks while the module default remains encrypted | Applied in QA; approval required before using an unencrypted host disk outside this lab |
| Route Appointment dependencies through the ALB | Appointment resolves Identity and Patient through private ALB aliases, so SG ingress/egress is generated from one dependency map on ports 8081 and 8082 | Implemented and validated in QA |
| Do not adopt bridge automatically | It would require public subnet/IGW design, target-group changes and port-collision review | Decision pending approval |
| Separate IAM roles | Host role, task execution roles and optional application task roles have distinct responsibilities | Implemented offline |
| No application Task Role by default | No confirmed application AWS API requirement exists | Implemented offline |
| QA NAT is conditional | A single NAT path is cheaper than nine Interface Endpoints for the economic QA profile and is present only while the active QA runtime is enabled | Implemented and deployed in active QA |
| Private endpoints remain optional | They remain available when `private_endpoints=true`; they are not created together with the NAT profile | Implemented offline |
| Shared is a separate owner | Peering acceptance, return routes, AD and Bastion remain Shared responsibilities | Confirmed; unchanged |
| QA uses logical database isolation | One private Single-AZ RDS instance is shared physically; each enabled service keeps its own database and role contract | Implemented offline |
| PROD database isolation remains configurable | The same module supports logical or physical placement and independently configurable Multi-AZ capacity | Implemented offline; no PROD resources provisioned |
| Database capacity is environment input | Allocated storage and backup retention are explicit deployment inputs with RDS bounds | Implemented offline |
| PostgreSQL bootstrap runs from the approved private operator path | A PowerShell/psql bootstrap reads Secrets Manager values without putting them in Terraform, arguments or repository files and reconciles roles, databases and grants idempotently | Implemented offline; real RDS execution pending |
| RDS stop is an operational action | Terraform preserves protected RDS resources; AWS stop/restart scheduling and the seven-day automatic restart are documented outside Terraform | Documented; AWS validation pending |
| ALB and HTTP API have dedicated modules | `load-balancer` owns the single internal ALB, target groups, listeners and path rules; `api-gateway` owns HTTP API, VPC Link, routes, throttling and access logs | Implemented offline |
| API Gateway uses ALB by default | The optional legacy NLB integration remains only for the approved private discovery profile; normal HTTP API traffic uses one ALB VPC Link | Implemented offline |
| QA inactive removes ALB | QA inactive removes ALB and its listeners/target groups while preserving VPC, ECS definitions, databases, secrets and state | Implemented offline; AWS cost behavior pending |
| Reuse the QA release bucket for storage contracts | `qa-releases` remains the single private bucket for Web ingress material, artifacts and backups; no duplicate storage bucket is introduced | Implemented offline |
| CloudFront is explicit opt-in | S3 remains private; the default `d*.cloudfront.net` mode is available for static validation, while the complete custom-domain/API mode remains gated by DNS, ACM and API approval | Implemented offline |
| Keep Cloudflare Pages during migration | Pages Functions currently cover behavior S3 cannot provide, including proxy/authentication, cookies, CSRF and gRPC-Web handling | Confirmed; migration pending |
| Publish non-sensitive deployment contracts in SSM | The new `parameters` module publishes only IDs, names, ARNs and endpoints under `/alergoassist/<environment>/`; Secrets Manager remains the only credential store | Implemented offline |
| Omit unavailable-resource parameters | QA inactive and unconfigured capabilities publish no ECS, ASG, ALB, API Gateway or RDS parameter; persistent network references remain available | Implemented offline |
| Close the integrated Terraform foundation | Validate all roots with disabled backends and run every existing Terraform test once after the 2.1-2.7 changes; no AWS plan or state operation is part of this closure | Validated offline; AWS validation pending |
| Use npm workspaces with Turborepo | The root workspace contains the existing frontend and one metadata package per backend microservice; Maven, Gradle and Cargo remain the specialized build tools | Implemented locally; CI adoption pending |
| Keep one root npm lockfile | The root `package-lock.json` is the dependency contract for workspace installation; frontend workflows consume it and Newman keeps its independent test lockfile | Implemented locally and in CI |
| Pin native Linux frontend bindings | `lightningcss-linux-x64-gnu` and `lightningcss-linux-x64-musl` are explicit optional root dependencies so Linux installation does not rely on incidental transitive resolution | Implemented locally; Linux CI verification pending |
| Use the catalog for CI selection | CI derives the affected backend matrix and frontend gate from `.github/qa-services.json`; root workspace changes select all workspace consumers | Implemented offline |
| Keep CI/CD responsibilities separate | CI validates affected components; QA CD publishes immutable ECR images, invokes the guarded Terraform preflight and records releases without moving Terraform ownership into Turborepo | Implemented offline; AWS validation pending |
| Authenticate Testcontainers at CI runner boundary | Repository secrets `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` are available; CI logs into Docker Hub with `--password-stdin` before Maven/Testcontainers tests. Ryuk and security controls remain enabled | Implemented in workflow; hosted-runner validation pending |
| Use release-please for official SemVer | It creates a reviewable release PR from Conventional Commits, updates the root Node version/changelog and creates official tags only from `main`; no second release tool is introduced | Implemented offline; GitHub approval pending |
| Keep QA non-SemVer | QA artifacts continue to use commit SHA and immutable image digest; only approved `main` releases receive official SemVer tags | Implemented in workflow contract |
| Record release provenance separately | A published `main` tag is matched to a successful ancestor QA deployment and its image/digest map is stored as a small workflow artifact; JAR/APK/desktop binaries remain outside GitHub Releases | Implemented offline; GitHub validation pending |

## CI/CD boundary

The delivery sequence is separate: the catalog selects affected services, CI runs their tests and builds, QA CD publishes immutable ECR images and updates ECS directly, Terraform handles infrastructure-only changes, and a release job records the service/image baseline. Turborepo coordinates workspace tasks only; it does not own Terraform state, AWS credentials or release promotion.

## IAM boundary

The Container Instance Role is limited to ECS agent registration/control-plane actions, SSM channels and the ECR pull actions required by an EC2 container host. Task Execution Role ARNs are supplied per service and are responsible for task image/log/secret operations. Applications receive no Task Role unless a future requirement identifies a specific AWS API use.

AWS Academy accounts may explicitly set `deployment.instance_profile_name = "LabInstanceProfile"` to reuse the existing profile and set `allow_shared_execution_role = true` with `execution_role_arns` pointing to the existing `LabRole` for the enabled QA services. Terraform then creates neither an instance role nor an instance profile, and never manages the Academy-owned objects. This is a documented least-privilege exception forced by the Academy `CreateRole` restriction: `LabRole` is shared by task execution and must not be assigned as an application Task Role. QA remains inactive until ECR, ECS and runtime approvals are complete.

For cross-account ECR, Shared repository policies grant only the QA `LabRole` principal the read actions `ecr:BatchGetImage`, `ecr:GetDownloadUrlForLayer` and `ecr:BatchCheckLayerAvailability` on the four named repositories. QA still needs `ecr:GetAuthorizationToken` on `*`; no repository write or administrative action is required. The four Shared repository policies were updated manually and are not Terraform-managed.

QA Pages is optional in `QA_DEPLOYMENT_JSON`. When `load_balancer.qa_pages` is absent, Terraform QA preparation may proceed without Pages, certificates or an origin secret. When it is present, the workflow requires `enable_execute_api=true` and retains the Pages secret and Terraform preconditions.

The Linux x86-64 launch configuration retains IMDSv2 and enables ECS task IMDS blocking for `awsvpc`. The Windows-specific `ECS_ENABLE_AWSLOGS_EXECUTIONROLE_OVERRIDE` setting is not enabled because the current runtime is Linux; its need with the approved AMI remains an AWS validation item.

## Connectivity boundary

The NAT profile uses one public NAT subnet, one Internet Gateway, one EIP, one NAT Gateway and a private application route. It is enabled only when QA, EC2, `start_ec2=true`, `qa_mode=active` and `nat_gateway=true`. Inactive QA removes that conditional path while retaining the VPC, private subnets, databases, secrets and state. This is a Terraform design; no AWS resource has been created.

## CD boundary

QA CD now consumes `QA_AWS_ACCOUNT_ID` and `SHARED_AWS_ACCOUNT_ID` from protected GitHub variables and fails closed when the caller identity does not match. The ECS cluster name is read from the non-sensitive SSM contract `/alergoassist/qa/ecs/cluster_name`; no former QA account or literal cluster name is part of the workflow contract.

The current delivery path is selective catalog -> immutable ECR publication -> guarded ECS application deployment -> ECS/ALB health verification -> release marker. Terraform owns the baseline task definition, service wiring, cluster, capacity, network and security; CD owns subsequent task-definition revisions and `update-service`. Terraform ignores only `task_definition`; EC2 `desired_count` remains Terraform-managed so QA inactive can return to active capacity. Fargate retains its `desired_count` ignore because Application Auto Scaling owns that value. Combined application and infrastructure changes fail closed until separated.

### QA runtime crypto and ingress boundary

The QA EC2 activation profile keeps `load_balancer` and `http_api` unset until a same-account ACM certificate and approved TLS hostname exist. API Gateway VPC Link backend verification must not be weakened to accept the internal QA CA. The internal CA remains limited to service-to-service TLS and Java truststores.

The existing QA CA private key is DPAPI-protected. The preparation script reads its passphrase locally and sends it to OpenSSL through stdin for certificate signing; it never exposes the passphrase in process arguments, logs or Terraform. Fresh server certificates and PKCS#12 stores are staged outside the repository at `qa-runtime-material-staged2`; the original CA, JWT, AD and RDS artifacts remain unchanged.

The approved QA runtime now uses the internal ALB discovery profile: listeners `8081`, `8082` and `8083`, IP target groups and private Route 53 aliases for Identity, Patient and Appointment. Cloud Map is disabled because AWS Academy denies private namespace creation. The ECS cluster has two registered EC2 instances, and the three services have one healthy task each. Consultation persistence remains configured, but its workload is not deployable.

External API access is not enabled by this state. The existing API Gateway module can create an HTTP API and VPC Link to the ALB, but the current internal profile intentionally rejects that combination until a shared ALB TLS listener, an approved hostname and an API-Gateway-trusted certificate chain are available. The private QA CA is not used with `insecureSkipVerification`; doing so would weaken backend certificate validation. CloudFront can serve a static release through its generated HTTPS hostname without a custom domain, but the browser application remains non-functional until an API origin is available. The complete custom-domain web mode additionally requires a public DNS name and same-account `us-east-1` ACM certificate.

The minimum next approval is therefore external TLS/DNS, not a rebuild of ECS, RDS, ALB, VPC or Route 53. Once approved, add the non-secret hostname/certificate inputs, generate a plan that contains only the intended listener/API/web resources, and validate the resulting endpoint before enabling any release workflow.

PROD promotion is prepared but disabled behind `PROD_DEPLOY_ENABLED`, `PROD_PROMOTION_APPROVER`, the `prod-approval` environment and `enabled=false`. It reads a successful QA deployment marker, copies exact ECR manifests from Shared to PROD with `batch-get-image`/`put-image`, requires immutable destination repositories, and verifies the resulting digest. It does not deploy PROD ECS services because PROD is not provisioned.

Official releases are prepared only by `release-please` on `main`, on the first and fifteenth of each month or by manual dispatch. The generated PR is the approval point; merging it creates the SemVer tag and changelog. QA pushes and QA deployment markers do not create SemVer tags. Release provenance validates that the QA image baseline is an ancestor of the official tag before recording its digests.

## Runtime image decision

- The four runtime stages use the official `eclipse-temurin:21-jre-jammy` amd64 image pinned to digest `sha256:48841ca9a17ccf207f8dcdb68fb35032e1994620c3a2458868ffbcd5afe9c3ba`.
- Ubuntu Jammy was selected after Alpine scans reported unresolved HIGH findings in available repository revisions. The runtime keeps Java 21, `wget` health checks, UID/GID 10001 and existing entrypoints; `apt-get upgrade` applies current Jammy security updates and removes package indexes from the final layer.
- Spring Boot remains 4.1.4; local execution resolved Tomcat 11.0.30, removing the earlier Tomcat finding. No workflow, Terraform, AWS or business-logic changes were made.
- Local Docker builds and Trivy scans passed for all four images with 0 HIGH and 0 CRITICAL. The Consultation protobuf Maven issue remains a Windows-local validation blocker; its packaged Docker build succeeded, while Linux CI confirmation is pending.
- Jammy images are larger than the retained Alpine comparison images. This is an accepted security/operability trade-off subject to CI and runtime validation.

## QA runtime activation profile

The local QA activation profile selects ECS on EC2 with two proposed `t3.medium` hosts, the confirmed ECS-optimized AL2023 AMI, `LabInstanceProfile`, and `LabRole` as the explicitly approved shared Task Execution Role for Identity, Patient and Appointment. Consultation remains database-prepared but is excluded from ECS. NAT is conditional on active QA; private interface endpoints remain disabled. The profile uses only the three approved immutable ECR digests and preserves the existing RDS credentials.

The single internal ALB and HTTP API VPC Link are not enabled in the local profile yet. Terraform requires a same-account ACM certificate and a valid TLS server name for this EC2/ALB integration, and no QA certificate ARN has been confirmed. This is a real approval/input blocker, not a placeholder value to commit or apply.

The internal QA CA is suitable for ECS service-to-service TLS, RDS trust and Java truststores, but it is not treated as an API Gateway backend trust anchor. The current VPC Link integration verifies the ALB server name and does not opt into insecure certificate verification; therefore a private CA cannot be silently substituted for the pending ACM/domain decision.

Consultation persistence and deployment are separate controls. `consultation_enabled` retains its database, secret and security contract; `consultation_deployable` controls inclusion in ECS/Fargate workloads and defaults to `false`. This keeps the contract available without requiring an image, execution role or Task Definition for the initial QA runtime.

QA EC2 may use `patient_identity_private_ca` when the internal CA is the approved Identity certificate authority. The existing validated Appointment truststore is reused for Patient; the initializer adds the two Patient truststore fields only when `-PatientIdentityPrivateCa` is explicitly supplied.
