CREATE TABLE consultation_operations (
    id UUID PRIMARY KEY,
    operation_key VARCHAR(100) NOT NULL UNIQUE,
    operation_type VARCHAR(16) NOT NULL CHECK (operation_type IN ('CREATE', 'COMPLETE')),
    appointment_id UUID NOT NULL,
    consultation_id UUID,
    desired_status VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL,
    last_error VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX consultation_operations_pending_idx ON consultation_operations (available_at, id) WHERE status = 'PENDING';

CREATE TABLE consultation_audit (
    id UUID PRIMARY KEY,
    consultation_id UUID NOT NULL REFERENCES consultations(id),
    actor_id UUID NOT NULL,
    action VARCHAR(32) NOT NULL CHECK (action IN ('CONSULTATION_CREATED', 'CONSULTATION_UPDATED', 'CONSULTATION_COMPLETED')),
    occurred_at TIMESTAMPTZ NOT NULL,
    correlation_id UUID NOT NULL
);
CREATE INDEX consultation_audit_history_idx ON consultation_audit (consultation_id, occurred_at, id);
