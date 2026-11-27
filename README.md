
<div align="center">

# AlergoAssist

### Intelligent Platform for Specialized Allergy Care Management

</div>

---

## About AlergoAssist

AlergoAssist is a distributed, cross-platform software
solution designed to optimize the administrative and
clinical management of a healthcare facility specializing
in allergology.

The project addresses the need to centralize patient
information, facilitate clinical follow-up, and improve
the organization of processes related to the care
of allergic diseases.

The platform integrates healthcare management tools,
process automation, and artificial intelligence,
providing allergists and administrative staff with
an integrated, organized, and secure working environment.

Its microservices architecture enables components
to be developed, scaled, and deployed independently,
adapting to the needs of the healthcare facility.

## Objective

To provide a comprehensive technological solution
that facilitates the management of patients, medical
consultations, allergy histories, and clinical information,
incorporating intelligent tools that support healthcare
specialists and improve the efficiency of clinical
and administrative processes.

## Key Features

### Administrative Management

- User, role, and permission management.
- Patient registration and management.
- Patient assignment to specialists.
- Medical appointment and schedule management.
- Automated notifications and reminders.

### Clinical Management

- Electronic medical record management.
- Medical consultation recording and follow-up.
- Allergy history and allergic reaction management.
- Allergy test and result recording.
- Diagnosis and treatment follow-up.
- Centralized access to clinical information.

### Intelligence and Automation

- Intelligent assistance for healthcare specialists.
- Clinical information processing and analysis.
- AI-assisted clinical summary generation.
- Statistics and performance indicator visualization.
- Administrative process automation.

## Artificial Intelligence

AlergoAssist incorporates artificial intelligence
into its proposed architecture through Large Language
Models (LLMs), designed to process clinical information
and support healthcare professionals specializing
in allergology.

The intelligent component will focus on:

- Analyzing medical and allergy histories.
- Organizing relevant patient information.
- Generating medical record summaries.
- Identifying potential patterns in recorded information.
- Facilitating information review during medical consultations.
- Supporting clinical report preparation.

Artificial intelligence will serve as an assistive tool
for healthcare specialists without replacing their
professional judgment or independently diagnosing
conditions or prescribing treatments.

Generated results must be reviewed and validated
by authorized healthcare professionals.

## Cross-Platform Support

AlergoAssist is designed to provide access to its
functionalities across multiple platforms while maintaining
centralized communication with backend services.

| Platform | Technology | Purpose |
|---|---|---|
| Web | React and TypeScript | Administrative and clinical management |
| Mobile | Capacitor | Mobile access to authorized features |
| Desktop | Tauri | Management from desktop workstations |

Access to platform functionalities will be determined
by each user's assigned roles and permissions.

## Software Architecture

The platform is based on a distributed architecture
composed of specialized microservices, where each
service manages specific responsibilities within
the business domain.

The solution incorporates the following architectural
styles and patterns:

- Microservices Architecture.
- Hexagonal Architecture (Ports and Adapters).
- Event-Driven Architecture.
- Command Query Responsibility Segregation (CQRS).
- API Gateway.
- Database per Service.

This architecture aims to provide modularity,
scalability, maintainability, availability, and
low coupling between system components.

## Technology Stack

### Backend

| Technology | Purpose |
|---|---|
| Java 21 | Primary backend programming language |
| Spring Boot | Microservices development |
| Spring Security | Authentication and authorization |
| Spring Data JPA | Data persistence |
| Hibernate | Object-relational mapping |
| Maven | Dependency management and build automation |
| Flyway | Database migrations |
| Swagger / OpenAPI | API documentation |

### Frontend

| Technology | Purpose |
|---|---|
| React | User interface development |
| TypeScript | Statically typed frontend development |
| Vite | Development and build tooling |
| Capacitor | Mobile application development |
| Tauri | Desktop application development |

### Databases and Storage

| Technology | Purpose |
|---|---|
| PostgreSQL | Structured data persistence |
| Amazon RDS | Managed relational databases |
| Amazon Aurora | Managed relational data persistence |
| Amazon DynamoDB | NoSQL data storage |
| Redis / ElastiCache | Data caching |
| Amazon S3 | Object and document storage |
| Amazon Athena | Analytical queries on stored data |

Each microservice will manage its own data,
maintaining persistence independence and
separation of responsibilities.

### Distributed Communication

| Technology | Purpose |
|---|---|
| REST | HTTP-based service communication |
| gRPC | Internal service-to-service communication |
| Webhooks | Integration and event notifications |
| Apache Kafka | Event streaming and distribution |
| RabbitMQ | Asynchronous messaging |
| MQTT | Publish-subscribe communication |

### Artificial Intelligence and Automation

| Technology | Purpose |
|---|---|
| LLM | Intelligent assistance and information processing |
| n8n | Business process automation |

### Security

| Technology | Purpose |
|---|---|
| Spring Security | Service and resource protection |
| JWT | Token-based authentication |
| Active Directory | Identity integration |
| Cloudflare | Perimeter security |
| AWS Secrets Manager | Secure secrets management |

### Observability

| Technology | Purpose |
|---|---|
| SLF4J / Logback | Event and application logging |
| Spring Boot Actuator | Service health and metrics |
| Micrometer | Metrics instrumentation |
| OpenTelemetry | Distributed tracing |
| Prometheus | Metrics collection |
| Grafana | Visualization and monitoring |
| Sentry | Error tracking |
| Site24x7 | Availability monitoring |

### Infrastructure and DevOps

| Technology | Purpose |
|---|---|
| Amazon Web Services | Cloud infrastructure |
| Docker | Application containerization |
| Amazon ECR | Container image registry |
| Amazon ECS / Fargate | Container execution |
| Kubernetes / Amazon EKS | Container orchestration |
| Terraform | Infrastructure as Code |
| GitHub Actions | Continuous Integration and Continuous Deployment |

### Software Quality

| Technology | Purpose |
|---|---|
| JUnit | Unit testing |
| Mockito | Dependency mocking |
| Testcontainers | Integration testing |
| Postman / Newman | Functional API testing |
| k6 | Load testing |
| Playwright | End-to-end testing |

## Infrastructure

AlergoAssist is designed around an AWS-based cloud
infrastructure managed through Terraform and focused
on deploying containerized microservices.

The infrastructure will be designed to provide:

- Service scalability.
- High availability.
- Network isolation and security.
- Environment independence.
- Load balancing.
- Centralized monitoring.
- Data backup and recovery.

## Security and Privacy

The platform incorporates authentication mechanisms,
role-based authorization, secure communication,
secure credential management, and controlled
access to clinical information into its design.

Only fictitious data will be used throughout
development and testing.

## Project Status

AlergoAssist is currently under active development.

The features, architectural components, and technologies
described represent the target design of the platform
and will be progressively implemented and validated.

---

<div align="center">

**AlergoAssist**

*Intelligence and technology for better allergy care management.*

</div>
