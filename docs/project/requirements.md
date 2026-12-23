# Project requirements

## Confirmed in the available context

- Shared remains operational, independent and unmodified.
- The exhausted legacy QA account and its state are not reused.
- QA and PROD use common Terraform contracts with different capacity profiles.
- ECS on EC2 is the target runtime; Fargate remains an existing alternative.
- The current EC2 design uses `awsvpc`, Cloud Map and one internal ALB.
- Bridge networking, Eureka, Service Connect, NLB, Data Host, brokers, n8n and observability expansion are not part of the current phase.
- Consultation remains disabled for the initial deployment.
- Microservices remain independent with separate task definitions, services, images, secrets and deployments.
- No NAT Gateway, public edge, unnecessary endpoint fleet or other AWS resource is to be added without justification.
- No frontend, backend, Shared resources or GitHub Actions changes are authorized in this infrastructure phase.
- Validation must be offline and use simulated providers with the backend disabled.

## Academic requirements known from the context

- The instructor requires an organization inspired by VotaSeguro.
- The infrastructure must preserve REST, TLS, private discovery, AD/LDAPS and independent microservice contracts.
- The work must be delivered in small controlled phases and stop at the approved phase boundary.

## Pending consolidation

The professor's complete rubric, grading weights, mandatory diagrams, naming rules, required screenshots, cost ceilings and any required AWS Academy service allowlist were not available in the Codex context. They must be consolidated before a deployment or final academic submission; no additional requirements are assumed here.
