# Implementation status

## Implemented

- Terraform roots for Shared, QA, PROD, QA releases and QA web remain separate.
- Network and security modules are extracted with state-address `moved` blocks.
- `app-cluster` contains ECS cluster, Launch Template, ASG, Capacity Provider and independent EC2 services.
- QA/PROD capacity contracts, QA active/inactive behavior and Fargate alternative exist.
- IAM roles are separated in the EC2 task contract.
- Explicit DNS, database, service, AD, endpoint and optional NAT egress rules are defined.
- Conditional QA NAT resources are prepared but disabled by default.

## Validated offline

- Previous Phase 2.3 result: 46 Terraform tests passed.
- Phase 2.3.1 affected suites: `app-cluster` 4 passed and `environment` 29 passed.
- Root `terraform validate` passed for QA, PROD, QA releases, QA web and Shared after the current changes.
- `terraform fmt -check -recursive` and `git diff --check` passed after the current changes.

These results use mocked providers and backend-disabled local initialization. They do not prove AWS behavior.

## Not deployed

- No AWS resource was created or changed.
- No remote backend was initialized.
- NAT, EIP, Internet Gateway and public NAT subnet are only conditional Terraform resources.
- ECS private control-plane endpoints `ecs`, `ecs-agent` and `ecs-telemetry` were not added automatically.

## Pending

- Validate the approved ECS AMI, Academy IAM permissions, ECS Agent registration and task execution roles in AWS.
- Confirm whether QA external service calls require the NAT profile.
- Confirm ENI density and practical CPU/memory capacity for the selected instance type.
- Confirm the complete professor rubric and submission requirements.

## CI/CD compatibility

GitHub Actions were not modified. Future CI/CD must pass approved execution role ARNs and immutable image digests while updating only the affected service. Terraform must retain ownership of cluster, ASG, Capacity Provider, networking and service wiring.
