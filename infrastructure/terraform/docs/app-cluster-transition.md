# ECS sobre EC2 transition

## Implemented scope

`modules/app-cluster` is the EC2 runtime path for the existing microservice workload map. It creates one ECS cluster, one ECS-optimized x86-64 Launch Template, one Auto Scaling Group, one instance profile, one ECS Capacity Provider and one ECS service/task-definition pair per enabled service. The former per-service `aws_instance` resources were removed; EC2 instances are capacity, not microservice ownership.

Fargate remains the existing alternative. `deployment.runtime` selects exactly one path: `fargate` keeps the existing Fargate resources and `ec2` uses `app-cluster`. The paths are not created simultaneously for the same environment. Consultation remains absent unless its existing explicit QA enablement is used; the EC2 integration does not enable it.

## Capacity profiles

| Environment | Default EC2 profile | Active behavior | Inactive behavior |
| --- | --- | --- | --- |
| QA | Configurable AMI, `t3.medium` candidate, min/desired/max normally `1/1/1`, one task per service | Starts the ASG at the configured capacity and desired task count | ASG min/desired/max become `0`, Capacity Provider managed scaling is disabled, services remain defined with desired count `0` |
| PROD | Configurable two/three-AZ subnets, higher min/desired values, two tasks per service as the target | Uses the independent PROD capacity settings | PROD has no dependency on `qa_mode`; its active/inactive decision remains its own runtime configuration |

The AMI is an explicit input and must be an approved ECS-optimized x86-64 AMI. `t3.medium` is only a candidate; CPU, memory, quotas, placement and ECS-agent overhead still require validation in AWS. The module rejects incoherent ASG limits and non-positive task reservations offline.

## Network decision

The selected mode is `awsvpc`:

- Each task receives its own private ENI and keeps the existing service security group.
- Existing ALB target groups already use `target_type = "ip"`, so no target-group conversion is needed.
- Cloud Map remains the private service-discovery mechanism for EC2.
- `bridge` was not selected because it would require host-port allocation and would weaken the current per-task SG/ALB-IP model.
- `host` was rejected because fixed ports (`8081`–`8085`) would conflict when several services share one host and would reduce isolation.

EC2 runs in the existing private application subnets with `assign_public_ip = false`. No public IPv4, IGW, NAT Gateway or NLB is added. Because the subnet route design has no internet egress, active EC2 requires the existing private interface endpoints for ECR API, ECR DKR, Secrets Manager, CloudWatch Logs and SSM, plus the existing S3 gateway endpoint. This is a deliberate cost/viability trade-off: the endpoints are conditional on EC2, not default infrastructure.

## Connectivity matrix

| Consumer | Destination | Mechanism | Status |
| --- | --- | --- | --- |
| ECS agent/tasks | ECR and S3 layers | Private ECR endpoints and S3 gateway | Terraform path prepared; AWS DNS/endpoint policy pending validation |
| ECS agent/tasks | Secrets Manager and CloudWatch Logs | Private interface endpoints | Terraform path prepared; IAM and endpoint policy require AWS validation |
| ECS host | SSM | SSM/SSM Messages endpoints and instance role | Prepared; Academy SSM permissions and agent registration require AWS validation |
| Service to service | Identity/Patient/Appointment | Private task ENIs, service SGs and Cloud Map | Offline graph verified; TLS and application health require AWS validation |
| Internal ALB | Services | Existing IP target groups and service SG rules | Existing path retained; EC2 target registration requires AWS validation |
| Identity | Shared AD | Existing peering, private DNS and LDAPS SG rules | Unchanged from network/security phase |
| Future Data Host | EC2 tasks | Private subnet/SG contract | Not implemented; no Data Host is created |

## QA active/inactive ordering

For an approved operational window, stop or drain ECS services first, set QA inactive, then apply the capacity reduction. The module sets service desired counts to zero, reduces the ASG to zero and disables Capacity Provider managed scaling. Persistent network, secrets, databases, log groups, task definitions and Terraform state remain. Verify that no external scheduler or CI/CD deployment changes desired count during the window.

Inactive mode does not make all costs zero. S3 state/storage, CloudWatch log retention, Secrets Manager, RDS or other persistent resources, and any interface endpoints that remain configured can continue to incur charges. Exact costs were not measured in this offline phase.

## Terraform and CD lifecycle

Terraform owns the cluster, capacity provider, Launch Template, ASG, IAM instance profile, task-definition shape, service wiring, network mode, ports, health checks and secret-field references. CI/CD will later own an individual service revision and service update. The intended boundary is:

1. Build and scan an immutable image.
2. Publish by digest to the existing service repository.
3. Register a new revision for only that service, preserving CPU, memory, ports, health checks, secrets and network mode.
4. Update only that ECS service and wait for deployment health.

The current phase does not modify workflows and does not add `ignore_changes` for task definitions or images. A future CI/CD implementation must avoid Terraform reverting a deployment, either by passing the immutable digest through a deployment input or by explicitly transferring ownership of the task-definition revision. It must not mutate ASG, Capacity Provider or network state as part of a service release.

## Validation boundary

Offline tests cover one shared cluster, Launch Template IMDSv2 and encrypted EBS, Capacity Provider association, QA/PROD capacity profiles, inactive capacity, independent services, invalid capacity rejection, Consultation absence and compatibility with the existing environment tests. AMI architecture, ECS-agent registration, endpoint DNS, IAM effectiveness, image pulls, ALB health and real capacity behavior remain AWS validation items and were not executed here.
