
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

### Monorepo y Turborepo

El repositorio utiliza npm workspaces y un único `package-lock.json` en la raíz. Los workspaces son `frontend` y cada directorio bajo `backend/services/*`. Los manifiestos de los microservicios backend son adaptadores mínimos: exponen comandos npm, pero Maven continúa siendo responsable de la compilación y las pruebas Java mediante el `pom.xml` padre.

La versión de Node requerida es `>=24 <25` y el proyecto declara npm `11.19.1`. La instalación reproducible desde la raíz es:

```bash
npm ci
```

Los comandos disponibles en el manifiesto raíz son:

```bash
npm run build       # Ejecuta la tarea build de los workspaces
npm run test        # Ejecuta test sin caché de Turborepo
npm run lint        # Ejecuta lint de los workspaces que lo definen
npm run typecheck   # Ejecuta typecheck sin caché
npm run graph       # Muestra el grafo de build sin ejecutar las tareas
```

También se puede invocar Turborepo directamente, por ejemplo:

```bash
npm run turbo -- run build --filter=@alergoassist/patient-service
npx --no-install turbo run verify --filter=@alergoassist/identity-service
```

La tarea `build` conserva salidas `target/**`, `dist/**` y `desktop-dist/**`. `verify` y `test` no usan caché porque incluyen validaciones que pueden depender del entorno o de Testcontainers. Los cambios en los manifiestos, lockfile, `pom.xml`, configuración Vite/TypeScript o Cargo invalidan las tareas relacionadas mediante `globalDependencies`. La caché local se guarda en `.turbo/` y está excluida del control de versiones.

Maven no es reemplazado por Turborepo: cada workspace Java delega en Maven, incluyendo sus módulos requeridos mediante `-am`. Turborepo solo coordina la selección y ejecución de esos comandos junto con las tareas npm del frontend; Gradle y Cargo conservan sus responsabilidades especializadas para Android y Tauri.

En CI, `scripts/ci/qa-service-catalog.mjs` compara los cambios con `.github/qa-services.json` y genera la matriz de servicios backend afectados y el indicador de frontend. CI instala el workspace raíz con `npm ci`, ejecuta `turbo run verify` únicamente para los servicios backend seleccionados y ejecuta las validaciones web y desktop solo cuando el catálogo detecta cambios frontend. Los controles agregados `Backend Build and Validation` y `Frontend Build and Validation` convierten los resultados selectivos en checks estables, incluyendo el caso legítimo sin cambios en el componente.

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

### Local service containers

The database-only workflow uses `compose.yaml`. Run `docker compose up -d identity-db`
or `docker compose up -d patient-db` when running Spring on the host.

To run both applications in Docker, use Compose 2.24.4 or later. Fill in the
database credentials in your local `.env` using `.env.example` as a reference.
Point `COMPOSE_JWT_PRIVATE_KEY_FILE` and `COMPOSE_JWT_PUBLIC_KEY_FILE` to the
existing PKCS#8 and X.509 PEM files outside the checkout, or generate a local pair
using the [Identity setup instructions](backend/services/identity-service/README.md#local-setup).
The bind-mounted files must be readable by UID/GID `10001:10001`. On Linux, grant
the private file access to that account through ownership or an ACL.

```powershell
docker compose -f compose.yaml -f compose.services.yaml up -d --build --wait
docker compose -f compose.yaml -f compose.services.yaml ps
```

The service overlay publishes the APIs on loopback ports 8081 and 8082, uses
private networks for each database, and removes the database port mappings.
Switching between modes can recreate the database containers with their existing
named volumes. Identity uses local HTTP to serve the host and Patient on the
Compose bridge. Active Directory and outbox dispatch are disabled in this stack.

For a fresh Identity database, use the administrator bootstrap settings from the
Identity setup instructions via a temporary third Compose file. Under
`services.identity-service.environment`, set the `IDENTITY_BOOTSTRAP_*` values
and point `IDENTITY_BOOTSTRAP_PASSWORD_FILE` to a read-only file mounted into
Identity. After bootstrap, recreate Identity with the two standard Compose files
to drop that mount and disable bootstrap. To stop the stack and keep its data, run
`docker compose -f compose.yaml -f compose.services.yaml down`.

### Windows desktop application

AlergoAssist Desktop packages the shared React application with Tauri. Install
Node.js 24, Rust stable with the Windows MSVC target, Microsoft C++ Build Tools
with a Windows SDK, and WebView2. Run these commands from `frontend/` in PowerShell
with disposable local Identity and Patient services listening on ports 8081 and 8082.

```powershell
npm ci
$env:ALERGOASSIST_DESKTOP_ENV = 'local'
npm run desktop:dev
```

Set `ALERGOASSIST_DESKTOP_IDENTITY_URL` and `ALERGOASSIST_DESKTOP_PATIENT_URL` to override
the local default endpoints. For QA and production, set `ALERGOASSIST_DESKTOP_ENV` to `qa`
or `production` and supply both approved HTTPS base URLs. A named gateway stage may be
included in the base URL. The selected endpoints are embedded at build time. HTTP is
accepted only in the `local` profile with a loopback IP address.

```powershell
npm run desktop:build -- --target x86_64-pc-windows-msvc -- --locked
```

The versioned NSIS installer is written under
`src-tauri/target/x86_64-pc-windows-msvc/release/bundle/nsis/`. Use a build configured
for the intended environment when distributing it. Windows Credential Manager stores
the refresh credential for the current Windows user, Identity endpoint, and environment.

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
