CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    event_version INTEGER NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(20) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    last_error VARCHAR(500),
    locked_until TIMESTAMPTZ,
    locked_by VARCHAR(100),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT ck_outbox_events_version CHECK (event_version > 0),
    CONSTRAINT ck_outbox_events_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_outbox_events_retry_time CHECK (next_attempt_at >= created_at),
    CONSTRAINT ck_outbox_events_publication CHECK (
        (status = 'PUBLISHED' AND published_at IS NOT NULL AND published_at >= created_at)
        OR (status <> 'PUBLISHED' AND published_at IS NULL)
    ),
    CONSTRAINT ck_outbox_events_lease CHECK (
        (locked_until IS NULL AND locked_by IS NULL)
        OR (status = 'PENDING' AND locked_until IS NOT NULL AND locked_by IS NOT NULL
            AND btrim(locked_by) <> '' AND locked_until >= created_at)
    )
);

CREATE INDEX idx_outbox_events_pending
    ON outbox_events (next_attempt_at, created_at, id) WHERE status = 'PENDING';
