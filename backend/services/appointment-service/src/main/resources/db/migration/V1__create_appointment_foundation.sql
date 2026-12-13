CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE appointments (
    id UUID PRIMARY KEY,
    patient_id UUID NOT NULL,
    doctor_id UUID NOT NULL,
    assignment_id UUID NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'SCHEDULED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT appointment_duration CHECK (
        ends_at > starts_at AND ends_at = starts_at + INTERVAL '45 minutes'
    ),
    CONSTRAINT appointment_status CHECK (status = 'SCHEDULED'),
    CONSTRAINT appointment_doctor_no_overlap EXCLUDE USING gist (
        doctor_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ),
    CONSTRAINT appointment_patient_no_overlap EXCLUDE USING gist (
        patient_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    )
);

CREATE INDEX appointments_doctor_start_idx ON appointments (doctor_id, starts_at, id);
CREATE INDEX appointments_patient_start_idx ON appointments (patient_id, starts_at, id);

CREATE TABLE doctor_schedules (
    id UUID PRIMARY KEY,
    doctor_id UUID NOT NULL UNIQUE
);

CREATE TABLE doctor_schedule_windows (
    id UUID PRIMARY KEY,
    schedule_id UUID NOT NULL REFERENCES doctor_schedules(id),
    day_of_week SMALLINT NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    starts_at TIME NOT NULL,
    ends_at TIME NOT NULL,
    CHECK (ends_at > starts_at),
    UNIQUE (schedule_id, day_of_week, starts_at, ends_at)
);

CREATE TABLE doctor_schedule_exceptions (
    id UUID PRIMARY KEY,
    schedule_id UUID NOT NULL REFERENCES doctor_schedules(id),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    CHECK (ends_at > starts_at)
);

CREATE INDEX doctor_schedule_exceptions_start_idx ON doctor_schedule_exceptions (schedule_id, starts_at, id);

CREATE TABLE appointment_audit_events (
    id UUID PRIMARY KEY,
    appointment_id UUID NOT NULL REFERENCES appointments(id),
    actor_id UUID NOT NULL,
    event_type VARCHAR(80) NOT NULL,
    correlation_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX appointment_audit_history_idx ON appointment_audit_events (appointment_id, occurred_at, id);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    appointment_id UUID NOT NULL REFERENCES appointments(id),
    event_type VARCHAR(80) NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ
);

CREATE INDEX appointment_outbox_pending_idx ON outbox_events (occurred_at, id) WHERE published_at IS NULL;

CREATE TABLE idempotency_records (
    actor_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL CHECK (length(btrim(idempotency_key)) > 0),
    request_hash VARCHAR(64) NOT NULL,
    appointment_id UUID REFERENCES appointments(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_id, idempotency_key)
);
