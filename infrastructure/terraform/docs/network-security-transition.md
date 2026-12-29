# Network and security transition

## Scope delivered

The `network` module owns the environment VPC, private application and data subnets, route tables, route associations, the default-deny VPC security group, the optional peering request to Shared, environment-side Shared routes, and the private AD Route 53 record. The `security` module owns the application security groups and the explicit rules for service-to-service HTTPS, Bastion administration, and Identity-to-AD LDAPS.

The environment root remains the composition boundary. Endpoints, runtime, service discovery, ALB, API Gateway, database invocation, Secrets Manager application secrets and flow-log delivery remain there until a later approved extraction. The existing optional private NLB path remains functional and was not replaced in this phase. No ECS-on-EC2, ASG, Data Host, NAT Gateway, CloudFront, NLB, or additional interface endpoint was introduced.

## Connectivity and security decisions

| Path | Current owner | Decision |
| --- | --- | --- |
| Environment application/data routing | `modules/network` | Private subnets and separate route tables; no public subnet or internet route is added by this phase. |
| Environment to Shared | `modules/network` plus the unchanged Shared root | Optional VPC peering request and explicit routes only. Shared acceptance and return routes remain an operator-controlled handoff. |
| AD LDAPS | `modules/network` and `modules/security` | Private DNS record and TCP 636 from Identity only; the configured AD address and Shared security-group coordination remain required. |
| Application traffic | `modules/security` | Service-specific groups and narrow rules remain separate; no broad inter-service ingress was added. |
| Bastion administration | `modules/security` | The configured Shared Bastion address reaches only the declared application ports. |
| API/ALB/NLB | `modules/environment` | Existing resources and protocols remain unchanged while the future replacement is evaluated. |

QA keeps two distinct AZ IDs. PROD accepts two or three distinct AZ IDs. Guardrails reject a single-AZ network and reject overlap with Shared's configured `/16` network. QA and PROD do not peer with each other.

## Cost impact

This change is an address and ownership refactor. It does not add an AWS resource class or increase the requested endpoint count. The eventual cost remains driven by the existing opt-in resources such as RDS, interface endpoints, load balancers, API Gateway, logs and runtime capacity. Actual prices and credits were not measured in this offline phase.

## State and transition procedure

1. Review the root-specific account ID, CIDR, AZ list and Shared handoff values locally.
2. Initialize only the intended new QA backend later, with `-backend=false` for validation and with a new private, encrypted, versioned S3 backend when deployment is explicitly approved.
3. Review the plan for the old resource addresses and the `moved` blocks in `modules/environment/moved.tf`; do not import or reuse the exhausted QA state.
4. Coordinate peering acceptance and Shared return routes separately. Shared's state remains independent and is not initialized or changed by this phase.
5. Apply the network/security extraction only during a separately approved migration window, then validate DNS, routes and security-group reachability before any workload change.

The current phase performed none of these state or AWS operations. The `moved` blocks are documentation for a future state-aware transition, not an executed migration.

## CI/CD boundary

The Terraform roots and local test fixtures are the only delivery artifacts changed by this phase. GitHub Actions, the existing microservice catalog, image ownership, service deployment and application code remain unchanged. CI/CD must later initialize each root independently with its own backend key and pass the authorized account ID; microservice releases must continue to deploy independently from Terraform lifecycle changes.

## Deferred work and acceptance boundary

The following remain outside this phase: ECS over EC2 and ASG, Data Host, SSM Parameter Store, Grafana LGTM, OpenTelemetry, n8n, MQTT, frontend migration and NLB substitution. Acceptance for this transition is limited to module validation, mocked tests, preserved resource addresses, explicit account/CIDR/AZ guardrails, and confirmation that Shared is untouched.
