# Patient Service

Patient Service owns administrative patient records, assignment history, audit events, and the patient outbox. It implements registration, scoped reads, demographic replacement, status changes, doctor assignment, and optional webhook delivery. It uses Java 21, Spring Boot 4.1.3, Spring Security, JPA, Flyway, PostgreSQL 16.16, Actuator, and Micrometer.

## Run locally

From the repository root, add the Patient Service keys from `.env.example` to your existing `.env`. Set a local PostgreSQL password and set `PATIENT_JWT_PUBLIC_KEY_PATH` to the trusted Identity RSA public PEM. The local profile reads `.env` from the process working directory.

| Setting | Local value |
| --- | --- |
| `PATIENT_DB_NAME` | `patient_db` |
| `PATIENT_DB_USER` | `patient_user` |
| `PATIENT_DB_PASSWORD` | Local password |
| `PATIENT_DB_PORT` | `5434` |
| `PATIENT_JWT_PUBLIC_KEY_PATH` | Path to the Identity X.509 `PUBLIC KEY` PEM, RSA 2048 bits or longer |
| `PATIENT_JWT_ISSUER` | `urn:alergoassist:identity` |
| `PATIENT_JWT_AUDIENCE` | `alergoassist-api` |
| `PATIENT_ALLOWED_ORIGINS` | Comma-separated explicit browser origins. Empty by default. |
| `PATIENT_SWAGGER_ENABLED` | `false`. Set to `true` to expose generated OpenAPI and Swagger UI. |

```powershell
docker compose --env-file .env.example config --quiet
docker compose up -d --wait patient-db
mvn -B -ntp -f backend/pom.xml -pl services/patient-service -am -DskipTests package
java -jar backend/services/patient-service/target/patient-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

The local HTTP listener is `127.0.0.1:8082`. PostgreSQL uses `127.0.0.1:5434` on the host, port `5432` in the container, and the `patient-db-data` volume. For other profiles, supply `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` through the process environment. Deploy behind HTTPS on a private network. Startup fails without a usable trusted public key.

## API and access

Supply the Identity access token as an `Authorization: Bearer` header. Patient Service validates the RS256 signature, configured issuer and audience, expiration, issued-at, optional not-before, maximum 15-minute lifetime, canonical UUID `sub`, `sid`, and `jti`, `token_use=access`, and string arrays for roles and permissions. Local verification can accept a revoked token until its signed expiration. CORS uses explicit origins without browser credentials. The service uses no authentication cookies.

| Method and path | Access and result |
| --- | --- |
| `POST /api/v1/patients` | Assistant with `PATIENT_CREATE`. Returns 201 and `Location`. |
| `GET /api/v1/patients` | Authorized roles with `PATIENT_READ`. Returns a scoped page. |
| `GET /api/v1/patients/{id}` | Authorized roles with `PATIENT_READ`. Returns a scoped projection or 404. |
| `PUT /api/v1/patients/{id}` | Assistant with `PATIENT_UPDATE`. Replaces demographics using the supplied version. |
| `PATCH /api/v1/patients/{id}/status` | Assistant with `PATIENT_UPDATE`. Requires status, reason, and version. |
| `PUT /api/v1/patients/{id}/assignment` | Assistant with `PATIENT_ASSIGN` and `DOCTOR_VERIFY`. Returns the active assignment and patient version. |
| `GET /api/v1/patients/{id}/assignments` | Assistant with `PATIENT_READ`. Returns pages of current and past assignments. |

Assistants with read permission see active and inactive patients and the administrative projection. Doctors see the clinical projection for active patients assigned to them. Nurses see a basic projection for active patients. Multiple roles combine their scopes per patient. ADMIN grants Prometheus access. Patient access requires the corresponding patient role and permission.

Lists accept `page` (default 0), `size` (default 20, maximum 100), `search` (case-insensitive name substring), `status`, `doctorId` (assistant only), and `sort` (`firstName`, `lastName`, or `createdAt` with `asc` or `desc`). The default is `lastName,asc`. UUID is the ascending tie-breaker. Queries apply scope to the results and total count.

Errors use RFC 9457 Problem Details. With Swagger enabled, `/v3/api-docs` and Swagger UI are public on the loopback-only local profile and require ADMIN on other profiles.

## Patient validation and persistence

- New patients are active and unassigned. Updates preserve the patient ID and creation metadata. Duplicate documents and stale versions return 409. Deactivation closes the current assignment in the same transaction as the patient change and audit event. Reactivation leaves the assignment history intact.
- Documents are trimmed using Unicode whitespace, uppercased using Java `Locale.ROOT`, and unique per document type across all statuses. Internal characters are preserved. `NATIONAL_ID` uses the proposed Ecuadorian ten-digit modulo-10 check. It accepts prefixes 01–24 with third digit 0–5 and consular prefix 30 with third digit 4 or 5. The check covers format and checksum. Issuance, validity, and ownership require an authoritative registry. Passport and other document types use normalization and length checks. [Registration prefixes](https://www.registrocivil.gob.ec/informativo/) · [Consular digit guidance](https://gitlab.gobiernoelectronico.gob.ec/mintel/ge/rutr/gobec/-/issues/597) · [INEC checksum methodology](https://www.ecuadorencifras.gob.ec/documentos/web-inec/Bibliotecas/Libros/Metod_para_transformar_registros_admin_en_registros_estad.pdf)
- The clinic calendar uses `America/Guayaquil`. Guardian name and phone are required until the 18th birthday. A February 29 birthday uses February 28 in a non-leap year. Age is derived for validation.
- V1–V4 create patients, assignment history, audit events, and the outbox. V5 locks the patient table, reports counts for unsupported sex values, invalid normalized document lengths, and normalized document collisions, and aborts before changing data when review is needed. Compatible documents are canonicalized. PostgreSQL enforces canonical numbers with the ICU root collation and retains the unique type/number pair. Allowed sex values are `MALE`, `FEMALE`, `INTERSEX`, and `UNKNOWN`. Resolve legacy incompatibilities explicitly against authoritative records before retrying V5. The synthetic fixture now uses `UNKNOWN`.
- The application coordinates domain rules and transactions through outbound ports. JPA entities stay inside the persistence adapter. Audit events use authenticated actor IDs and fixed descriptions. Status reasons live in assignment history when an assignment is closed.

## Doctor verification and assignment

Only active patients can receive assignments. The request supplies `doctorId`, a non-negative `version`, and an optional initial `reason`. Reassignment requires a non-blank reason of at most 255 characters. An eligible same-doctor request returns the current assignment and version, including for a stale submitted version. A genuine change requires the current version and increments it once. Reactivation leaves prior assignments closed. History is latest first with an ascending UUID tie-breaker and uses zero-based pages with size 20 by default and a maximum of 100.

Patient Service verifies the doctor through Identity's `GET /internal/v1/users/{id}/verification`. It relays the assistant's bearer access token and validated `X-Correlation-ID` for that request. The returned ID must match and the user must be `ACTIVE` with the `DOCTOR` role. An absent or ineligible doctor maps to 422. Identity authorization failures preserve 401 or 403. Transport failures, 429, and upstream 5xx map to 503. Invalid or unexpected responses map to 502, including bodies above 8 KiB. Redirects and automatic retries are disabled.

| Setting | Value |
| --- | --- |
| `PATIENT_IDENTITY_BASE_URL` | `http://localhost:8081` in the local profile. Supply a trusted HTTPS origin outside local development. |
| `PATIENT_IDENTITY_ALLOW_LOCAL_HTTP` | `true` in the local profile and `false` by default elsewhere. Opt in for HTTP on loopback or the trusted development host `identity-service` at port 8081. |
| `PATIENT_IDENTITY_CONNECT_TIMEOUT_MS` | `1000` |
| `PATIENT_IDENTITY_READ_TIMEOUT_MS` | `2000` |

Verification completes before the write transaction starts. Assignment, deactivation, and demographic writes lock the patient row and recheck its version. Assignment closes the previous row before inserting a new open row. Patient metadata, assignment history, audit, and the `PatientAssigned` v1 event commit together. A doctor's Identity status can change after verification.

## Appointment context

Use `GET /internal/v1/appointments/patients` to search by name and `GET /internal/v1/appointments/patients/{id}` to look up a single eligible patient. Both require an Identity bearer token with `PATIENT_APPOINTMENT_CONTEXT`. Administrators and assistants can read eligible patients. A caller acting only as a doctor can read patients currently assigned to their token subject. Nurses with only the nursing role have no access.

An eligible patient is active and has an assignment with no end timestamp. The response contains only `patientId`, `firstName`, `lastName`, `patientStatus`, `doctorId` and `assignmentId`. Detail returns 404 for missing, ineligible or out-of-scope patients. Search accepts `search` (up to 100 characters), `page` (0–10000) and `size` (1–100), sorts by last name then patient ID, and counts only eligible rows in scope. The server derives doctor scope from the token.

`GET /internal/v1/appointments/patients/{id}/rescheduling-eligibility` verifies activity for an existing appointment without resolving or returning the current assignment. It returns 204 with an empty body for an eligible patient. A doctor must have a current or historical assignment to the patient. Inactive, missing and out-of-scope patients return 404. The same appointment context permission applies.

These reads use Patient's own database. Consumers forward the caller's access token and correlation ID to Patient and Identity with bounded connect and response timeouts. The default timeouts are 1 second for connection and 2 seconds for response. A timeout, unavailable dependency or invalid response prevents verification.

## Outbox delivery

The [PatientAssigned schema](../../../docs/events/patient-assigned.schema.json) defines the persisted event. It contains event metadata and UUID references. The outbox ID is the event ID. Delivery uses a separate `X-Patient-Webhook-Secret` header. Store the secret outside Git and use a different secret for each environment.

| Setting | Value |
| --- | --- |
| `PATIENT_OUTBOX_ENABLED` | `false` by default |
| `PATIENT_OUTBOX_POLL_INTERVAL_MS` | `5000` |
| `PATIENT_OUTBOX_MAX_ATTEMPTS` | `5` by default, including the first attempt |
| `PATIENT_N8N_WEBHOOK_URL` | Trusted HTTPS destination, required when enabled |
| `PATIENT_N8N_WEBHOOK_SECRET` | Non-empty visible ASCII header secret, required when enabled |
| `PATIENT_N8N_ALLOW_LOCAL_HTTP` | `false` by default. Opt in for HTTP on loopback or the trusted development host `n8n`. |

Each poll claims up to 10 due events, one at a time, using PostgreSQL `SKIP LOCKED` and a 30-second lease. Claims consume an attempt and commit before network I/O. Expired leases can be reclaimed within the attempt budget. Completion requires the current lease token. A 2xx publishes the event. Transport errors, 408, 429, and 5xx retry after 30 seconds, 1 minute, 5 minutes, then 15 minutes. Higher configured attempt budgets retain the 15-minute delay. Redirects, permanent rejections, and exhausted attempts leave the event stored as `FAILED`. Error fields contain fixed categories. Webhook connect and socket timeouts are 1 and 2 seconds.

Delivery is at least once within the attempt budget. A crash after the receiver accepts an event can cause redelivery. The future n8n consumer needs durable deduplication by `eventId`. Live n8n workflow and email delivery remain outside this phase.

## Observability

| Endpoint | Access and behavior |
| --- | --- |
| `GET /actuator/health` | Public. Reports aggregate health, including database health, and probe group names. |
| `GET /actuator/health/liveness` | Public. Reports application liveness independently of PostgreSQL and Identity. |
| `GET /actuator/health/readiness` | Public. Reports application readiness and PostgreSQL health. Identity and webhook availability are outside this probe. |
| `GET /actuator/prometheus` | Requires a valid Identity access token with the `ADMIN` role. Expect 401 without a valid token, 403 with a valid token lacking that role, and 200 for an authorized scrape. |

Health responses expose aggregate status without component details. A healthy probe returns 200. Loss of database connectivity causes overall health and readiness to return 503 while liveness can remain 200.

| Micrometer name | Prometheus name | Type | Meaning and labels |
| --- | --- | --- | --- |
| `patient.assignment.completed` | `patient_assignment_completed_total` | Counter | Committed first assignments and reassignments. A successful same-doctor retry leaves the count unchanged. No labels. |
| `patient.assignment.rejected` | `patient_assignment_rejected_total` | Counter | Failed assignment requests, including authentication and authorization failures. `status` is the HTTP response code. |
| `patient.identity.verification` | `patient_identity_verification_seconds` | Timer | One sample per outbound verification, including eligible same-doctor retries. `outcome` is one of `eligible`, `ineligible`, `unauthenticated`, `forbidden`, `bad_gateway`, or `unavailable`. |
| `patient.outbox.pending` | `patient_outbox_pending` | Gauge | Pending v1 assignment events, including deferred and leased events. Values are capped at 10,001. No labels. |
| `patient.outbox.published` | `patient_outbox_published_total` | Counter | Events committed as published after successful delivery. No labels. |
| `patient.outbox.failed` | `patient_outbox_failed_total` | Counter | Events committed as terminal failures, including exhausted leases. No labels. |
| `patient.outbox.retries` | `patient_outbox_retries_total` | Counter | Delivery failures committed with a scheduled retry. No labels. |
| `patient.outbox.delivery.duration` | `patient_outbox_delivery_duration_seconds` | Timer | Webhook attempts. `outcome` is one of `SUCCESS`, `NETWORK_FAILURE`, `HTTP_RETRYABLE`, or `HTTP_REJECTED`. |

Timer series include `_count`, `_sum` and `_max`. The service also exposes standard JVM, process and HTTP server meters. HTTP server metrics identify matched Patient routes by template, such as `/api/v1/patients/{id}/assignment`. Custom labels use only HTTP statuses or fixed outcomes. Counters and timers reset with the process. Assignment and verification series appear once the associated activity occurs.

Both outbox modes refresh the cached pending gauge after a successful poll. It starts at zero and can retain its last value after a failed poll. With the dispatcher disabled, new assignments can raise the backlog while the delivery counters stay at zero and the delivery timer has no samples. With delivery enabled, terminal outcomes remove events from the backlog and scheduled retries remain pending. The delivery timer measures HTTP attempts, while the counters track committed outcomes.

Patient returns a validated UUID in `X-Correlation-ID`, generates one for missing or malformed input, and forwards it on the internal Identity verification request. Problem Details and audit events carry the same ID. Structured ECS logs include `correlation_id` where request or delivery context is available and use fixed messages with status or outcome fields. Patient and Identity keep Spring Web logging at INFO to suppress debug output that includes request paths and response payloads.

For a local check, use a running loopback service and obtain a short-lived access token from local Identity. The PowerShell example prompts for an ADMIN token without echoing it.

```powershell
$patient = 'http://127.0.0.1:8082'
foreach ($path in 'health', 'health/liveness', 'health/readiness') {
    Invoke-RestMethod -Uri "$patient/actuator/$path" -TimeoutSec 5
}
curl.exe --max-time 5 --silent --output NUL --write-out '%{http_code}\n' "$patient/actuator/prometheus"

$adminToken = [Net.NetworkCredential]::new('', (Read-Host 'Identity ADMIN access token' -AsSecureString)).Password
try {
    $response = Invoke-WebRequest -Uri "$patient/actuator/prometheus" -UseBasicParsing -TimeoutSec 5 `
        -Headers @{ Authorization = "Bearer $adminToken" }
    $response.Content -split '\r?\n' | Select-String '^# TYPE patient_|^patient_'
} finally {
    Remove-Variable adminToken -ErrorAction SilentlyContinue
}
```

Repeat the scrape with a disposable assistant token to check the 403 response. On a disposable database, scrape before and after a synthetic assignment and an idempotent retry to compare completion, verification, and pending metrics. For enabled delivery, use a loopback webhook stub and compare the delivery metrics and backlog after a poll.

To exercise Identity failure mapping and outbox delivery with the existing loopback HTTP stubs and Testcontainers, run from the repository root with Docker available.

```powershell
mvn -B -ntp -f backend/pom.xml -pl services/patient-service -am '-Dtest=PatientApiTests#mapsIdentityResponsesAndNeverRetriesOrFollowsRedirects,OutboxDispatcherTests' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

## Tests

Run with Java 21, Maven, and Docker. The tests generate temporary RSA keys and use disposable PostgreSQL containers with loopback HTTP stubs for Identity and the webhook.

```powershell
mvn -B -ntp -f backend/pom.xml -pl services/patient-service -am test
mvn -B -ntp -f backend/pom.xml clean verify
```

The [design OpenAPI](../../../docs/api/patient-service-openapi.yaml) and runtime OpenAPI each describe all seven operations.
