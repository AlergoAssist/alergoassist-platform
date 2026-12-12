ALTER TABLE outbox_events
    ADD COLUMN transport VARCHAR(8) NOT NULL DEFAULT 'KAFKA',
    ADD COLUMN event_sequence BIGINT,
    ADD COLUMN correlation_id UUID,
    ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN lease_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN failed_at TIMESTAMPTZ,
    ADD COLUMN last_error VARCHAR(32),
    ADD CONSTRAINT outbox_transport CHECK (transport IN ('KAFKA', 'RABBITMQ')),
    ADD CONSTRAINT outbox_attempts CHECK (attempts >= 0),
    ADD CONSTRAINT outbox_lease_pair CHECK ((lease_token IS NULL) = (lease_until IS NULL));

WITH historical AS (
    SELECT id, row_number() OVER (PARTITION BY appointment_id ORDER BY occurred_at, id) - 1 AS sequence
    FROM outbox_events
)
UPDATE outbox_events e
SET event_sequence = h.sequence,
    correlation_id = COALESCE((
        SELECT a.correlation_id
        FROM appointment_audit_events a
        WHERE a.appointment_id = e.appointment_id AND a.occurred_at = e.occurred_at
          AND a.new_value->>'version' = e.payload->>'version'
        LIMIT 1
    ), e.id),
    payload = payload - ARRAY['eventId', 'eventType', 'schemaVersion', 'occurredAt', 'appointmentId']
FROM historical h
WHERE h.id = e.id;

ALTER TABLE outbox_events
    ALTER COLUMN event_sequence SET NOT NULL,
    ALTER COLUMN correlation_id SET NOT NULL,
    ADD CONSTRAINT outbox_aggregate_sequence UNIQUE (transport, appointment_id, event_sequence);

-- Initialize reminders only for appointments that still have an upcoming reservation.
INSERT INTO outbox_events (id, appointment_id, event_type, schema_version, payload, occurred_at,
                           transport, event_sequence, correlation_id)
SELECT gen_random_uuid(), a.id, 'AppointmentReminderRequested', 1,
       jsonb_build_object('patientId', a.patient_id, 'doctorId', a.doctor_id, 'startAt', a.starts_at,
                          'appointmentVersion', a.version, 'action', 'UPSERT'),
       CURRENT_TIMESTAMP, 'RABBITMQ', a.version, e.correlation_id
FROM appointments a
JOIN LATERAL (
    SELECT correlation_id FROM outbox_events
    WHERE appointment_id = a.id AND transport = 'KAFKA' ORDER BY event_sequence DESC LIMIT 1
) e ON true
WHERE a.status IN ('SCHEDULED', 'CONFIRMED') AND a.starts_at > CURRENT_TIMESTAMP;

CREATE INDEX outbox_ready_idx ON outbox_events (available_at, id)
    WHERE published_at IS NULL AND failed_at IS NULL;
