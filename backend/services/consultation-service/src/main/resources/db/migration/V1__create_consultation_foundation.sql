CREATE TABLE consultations (
    id UUID PRIMARY KEY,
    appointment_id UUID NOT NULL UNIQUE,
    patient_id UUID NOT NULL,
    doctor_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('DRAFT', 'COMPLETED')),
    reason TEXT,
    symptoms TEXT,
    observations TEXT,
    diagnosis TEXT,
    treatment TEXT,
    recommendations TEXT,
    started_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT consultation_completion CHECK ((status = 'DRAFT' AND completed_at IS NULL) OR (status = 'COMPLETED' AND completed_at IS NOT NULL))
);
CREATE TABLE consultation_outbox (
    id UUID PRIMARY KEY,
    consultation_id UUID NOT NULL REFERENCES consultations(id),
    event_type VARCHAR(64) NOT NULL,
    event_version INTEGER NOT NULL CHECK (event_version > 0),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    correlation_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    failed_at TIMESTAMPTZ,
    last_error VARCHAR(32),
    CONSTRAINT consultation_outbox_lease CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);
CREATE INDEX consultation_outbox_ready_idx ON consultation_outbox (available_at, id)
    WHERE published_at IS NULL AND failed_at IS NULL;
