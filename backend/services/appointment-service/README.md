# Appointment Service

Appointment owns appointments, doctors' working schedules, audit events, outbox records and idempotency records. It uses Java 21, the parent-managed Spring Boot version and a private PostgreSQL 16.16 database. Flyway owns the schema. Domain rules, application use cases, HTTP and persistence adapters use separate packages.

## Local execution

Copy the Appointment settings from the root `.env.example` into your local configuration. Supply a local database password and the trusted Identity X.509 RSA public PEM. Use `COMPOSE_JWT_PUBLIC_KEY_FILE` for the container or `APPOINTMENT_JWT_PUBLIC_KEY_PATH` for a JVM on the host. The private signing key belongs to Identity. Compose publishes HTTP on loopback port 8083 by default. The isolated database is available on loopback port 5435 when using the base file alone.

```powershell
docker compose --profile appointment -f compose.yaml -f compose.services.yaml up --build appointment-service patient-service
```

To run the JVM on the host, start just the database and use the `local` profile from the repository root.

```powershell
docker compose -f compose.yaml up -d appointment-db
mvn -B -ntp -f backend/pom.xml -pl services/appointment-service -am package
java -jar backend/services/appointment-service/target/appointment-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

`GET /actuator/health/readiness` reports local application and database readiness with details hidden. Set `APPOINTMENT_SWAGGER_ENABLED=true` in the local profile to view `/swagger-ui/index.html` and `/v3/api-docs`. Swagger is disabled by default.

Set `APPOINTMENT_SCHEDULE_ZONE` to an IANA zone (default `America/Guayaquil`). Weekly windows use local times and ISO weekdays. Appointment and exception timestamps use `TIMESTAMPTZ`, so a schedule zone change does not reinterpret existing appointment instants.

## Database model and integration

- `appointments` stores patient, doctor and assignment UUIDs, scheduled timestamps and status. Patient owns the source assignment. Appointment keeps the doctor and assignment IDs present at booking.
- `doctor_schedules` has one schedule per doctor. `doctor_schedule_windows` stores multiple local windows per weekday and `doctor_schedule_exceptions` stores dated exceptions. The planned availability calculation uses these source records.
- `appointment_audit_events` links actor, correlation ID and event type to an appointment. `outbox_events` holds a versioned payload and publication timestamp. `idempotency_records` reserves keys per actor and can link successful requests to an appointment.

V1 enables `btree_gist` and enforces exactly 45 minutes. V2 adds statuses, optimistic versioning, cancellation details, exception reasons, audit values and the original response for idempotent replays. It retains both exclusion constraints with a predicate that frees cancelled slots. Half-open intervals can meet at a boundary. The database role needs to install `btree_gist` on a fresh database unless a database administrator has already installed it.

Appointment forwards the caller's existing Identity access token and correlation ID to the configured Identity and Patient origins. Set `APPOINTMENT_IDENTITY_BASE_URL` and `APPOINTMENT_PATIENT_BASE_URL` to trusted HTTPS origins outside local execution. Plain HTTP is allowed for explicit loopback and Compose service origins when `APPOINTMENT_ALLOW_LOCAL_HTTP=true`. The default connection and total request timeouts are `1s` and `2s`. Dependency calls finish before the Appointment write transaction begins. Patient eligibility and the doctor account are verified at that point. The booking stores the assignment observed in the response. A later reschedule checks activity while preserving the original IDs. Database writes, audit, the pending outbox event and the idempotency result commit together.

## API

All paths below are relative to `/api/v1/appointments`. Use an Identity bearer token. Responses include `X-Correlation-ID`. Administrative staff can see all appointments and doctors can see their own. Only administrators can change agendas.

| Method and path | Input and result |
| --- | --- |
| `GET /availability` | `patientId` and local `date`. Returns the patient's doctor, schedule timezone and available 45-minute slots. |
| `POST /` | `patientId`, `startAt` with an offset and an `Idempotency-Key` header. Returns 201 and the original representation on an equivalent retry. A different payload with the same actor and key returns 409. |
| `GET /` | Optional `patientId`, `doctorId`, `status`, `dateFrom`, `dateTo`, `page`, `size`, and `sort` (`startAt,asc` or `startAt,desc`). Dates are inclusive in the schedule zone. |
| `GET /{id}` | Scoped appointment detail. |
| `PUT /{id}` | `startAt` and `version`. Reschedules an upcoming scheduled or confirmed appointment with its original doctor and assignment. |
| `PATCH /{id}/status` | `status`, `version` and `reasonCode` for cancellation. |
| `GET /schedules/{doctorId}` | Weekly windows and exceptions in the optional date range. The default covers today through the next 30 days. |
| `PUT /schedules/{doctorId}` | Replace `windows`, each with ISO weekday name, local `startAt` and `endAt`. |
| `POST /schedules/{doctorId}/exceptions` | Add a `date` and `reasonCode`. Omit both local time fields for a whole day. |
| `PUT /schedules/{doctorId}/exceptions/{exceptionId}` | Replace a dated exception with the same shape as creation. |
| `DELETE /schedules/{doctorId}/exceptions/{exceptionId}` | Remove a dated exception and return 204. |

The slot grid starts at each weekly window's own start. Slots that cross an exception, conflict with the patient or doctor, or fall in the past are unavailable. Reservations and reschedules recheck the schedule. Shared locks protect reservations from concurrent agenda edits, and the database resolves conflicts between simultaneous appointments. Staff must resolve affected appointments before replacing a schedule or blocking time.

Scheduled appointments can move to confirmed, waiting or cancelled. Confirmed appointments can move to waiting, cancelled or no show. No show is allowed at or after the scheduled end. Waiting can move to consultation or cancelled. Consultation can move to completed. Completed, cancelled and no-show states are terminal. Cancellation reasons are `PATIENT_REQUEST`, `DOCTOR_UNAVAILABLE`, `ADMINISTRATIVE` and `OTHER`. The exception reasons are `ABSENCE`, `VACATION`, `LEAVE`, `TIME_BLOCK` and `NON_WORKING_DAY`.

Outbox version 1 records contain identifiers, status, times, version and a cancellation code when applicable. No patient demographics or clinical data are stored. This release writes pending events for later publication.

Run the focused PostgreSQL and HTTP checks with Docker available for Testcontainers.

```powershell
mvn -B -ntp -f backend/pom.xml -pl services/appointment-service -am verify
```
