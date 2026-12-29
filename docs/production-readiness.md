# Production readiness

This branch is based on QA commit `f7389e0`. The implementation keeps `shared`, `qa`, `cd-qa.yml` and application logic unchanged.

## Implemented locally

- `environments/prod` remains the production application and infrastructure root, using the existing partial state key `alergoassist/prod/terraform.tfstate`; it is not an empty PROD account.
- `environments/prod-web` is a separate state root for the production frontend. It reuses the validated S3 website module but does not enable it by default.
- HTTP S3 Website publication is an explicit academic exception. It is not an HTTPS clinical production solution; a real production deployment still needs an approved TLS edge (for example CloudFront or another approved managed edge).
- `cd-prod.yml` promotes the exact QA image digests, acquires a separate versioned S3 operation lock, rolls out Identity → Patient → Appointment sequentially, verifies running task digests, and restores previous task definitions on failure.
- Release Please runs from `main` on an explicit even-ISO-week cadence. Published SemVer releases package a debug-signed, non-production Android APK, checksums and metadata, and publish them below `releases/<tag>/` in the existing private release bucket.

## Required repository variables and secrets

Names only are documented here; values must remain in GitHub configuration or the approved local secret store.

| Area | Required names |
| --- | --- |
| PROD Terraform | `PROD_TF_STATE_BUCKET`, `PROD_TF_STATE_KEY` |
| PROD web Terraform | `PROD_WEB_TF_STATE_KEY`, `PROD_WEB_PUBLISH_ENABLED`, `PROD_WEB_ALLOW_HTTP`, `PROD_WEB_API_ORIGIN` |
| PROD account | `PROD_AWS_ACCOUNT_ID` and the three `PROD_AWS_*` credential secrets |
| promotion gate | `PROD_DEPLOY_ENABLED`, `PROD_PROMOTION_APPROVER` |
| release-to-PROD automation | `PROD_RELEASE_AUTOMATION_ENABLED` plus required reviewers on `prod-approval` |
| release preparation | `RELEASE_PLEASE_TOKEN` (PAT used by Release Please so the published event can trigger artifact packaging) |
| release artifacts | `RELEASE_BUCKET` and the same approved PROD credential set |

The PROD and PROD-web states must not reuse QA or QA-web keys. No `.tfvars`, state file, credential, token, or `.env` file is part of this change.

## Bootstrap and validation order

1. An authorized operator provisions the PROD baseline with the exact PROD backend bucket/key and the approved non-secret inputs. The CD workflow never runs Terraform apply.
2. Validate both roots with `terraform init -backend=false`, `terraform validate` and the `prod-web` mocked tests. Use a real backend only from an approved operator workstation and never copy an old state.
3. Publish a successful QA application release, then manually promote that exact release from `main` through `cd-prod.yml`.
4. Enable frontend publication only after the approved HTTPS edge and exact API CORS origin exist. The workflow deliberately refuses HTTP unless the explicit academic variable is true.
5. Release Please prepares the SemVer/changelog PR; after the release is published, the artifact workflow writes versioned objects and checksums. The desktop installer remains pending because no supported installer/signing contract exists.

## Deferred or blocked

- A production HTTPS edge and DNS/certificate ownership are architectural prerequisites for clinical use and are not invented here.
- Initial PROD Terraform bootstrap is intentionally separate from CD; the CD fails clearly if an ECS service baseline is absent.
- Android output is debug-signed for academic packaging and is not a production-signing solution. A signed production mobile release needs owner-managed signing credentials and policy.
- No AWS operation, state initialization, deployment, tag, release, commit or push was performed by this preparation.
