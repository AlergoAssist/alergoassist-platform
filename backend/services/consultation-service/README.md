# Consultation Service

MS-04 owns clinical consultations and their completion event. It uses Java 21, Spring Boot 4.1.3, PostgreSQL, Flyway, gRPC and Kafka. It does not query another service database.

## Local setup

The service listens on HTTP `127.0.0.1:8084` for health probes and gRPC on port `9094`. Configure `CONSULTATION_DB_*`, `CONSULTATION_JWT_PUBLIC_KEY_PATH` and `CONSULTATION_APPOINTMENT_ORIGIN` in the local process. The Appointment bearer token and `X-Correlation-ID` are propagated to the existing Appointment REST contracts. JWTs are never stored in PostgreSQL.

```powershell
docker run --name alergoassist-consultation-db -e POSTGRES_DB=consultation_db -e POSTGRES_USER=consultation_user -e POSTGRES_PASSWORD=local-only -p 127.0.0.1:5436:5432 -d postgres:16.16
mvn -B -ntp -f backend/pom.xml -pl services/consultation-service -am verify
```

## gRPC contract

The protobuf contract is in `src/main/proto/consultation/v1/consultation.proto` and exposes `CreateDraft`, `Get`, `UpdateDraft` and `Complete`. Authorization metadata uses `authorization: Bearer <Identity access token>` and optional `x-correlation-id`.

## Lifecycle

Creating a draft obtains patient and doctor identifiers only from Appointment. A `WAITING` appointment is advanced to `IN_CONSULTATION`. Completion stores the consultation and `ConsultationCompleted` outbox record atomically, then advances Appointment to `COMPLETED`. A remote failure is returned as a retryable dependency failure; repeated completion is idempotent for an already completed consultation.

The event is published to `consultation.events.v1` only when `CONSULTATION_KAFKA_ENABLED=true`. Clinical text is not logged.

## Recovery, TLS and operations

`consultation_operations` stores pending CREATE and COMPLETE intentions, retry metadata and the desired Appointment state. A new authenticated gRPC request for the same appointment or consultation resumes the operation idempotently. Appointment status transitions use its existing version compare-and-set contract, and the local database operation is committed separately; no distributed transaction is used.

There is deliberately no autonomous recovery after a process restart because the existing Appointment contract requires the user's bearer token and MS-04 does not persist it. A client must retry with a valid JWT. Future service-to-service authentication can replace this limitation without changing the local operation model.

Local gRPC runs without TLS only in the local profile. For QA/private deployment set `CONSULTATION_GRPC_TLS_ENABLED=true`, `CONSULTATION_GRPC_CERTIFICATE` and `CONSULTATION_GRPC_PRIVATE_KEY` to externally mounted certificate files. Keep port 9094 on the private network; do not publish it through a public gateway. Clients must send a deadline when `CONSULTATION_GRPC_REQUIRE_DEADLINE=true`.

The Kafka publisher claims rows with PostgreSQL `FOR UPDATE SKIP LOCKED`, a lease token and a 60-second lease. Delivery is at-least-once; consumers must deduplicate using the event's stable `eventId`. Failed rows remain stored with retry metadata and `failed_at` after the attempt budget for operational replay.
