ALTER TABLE appointments
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN cancelled_by UUID,
    ADD COLUMN cancelled_at TIMESTAMPTZ,
    ADD COLUMN cancellation_reason VARCHAR(24),
    DROP CONSTRAINT appointment_status,
    DROP CONSTRAINT appointment_doctor_no_overlap,
    DROP CONSTRAINT appointment_patient_no_overlap,
    ADD CONSTRAINT appointment_status CHECK (
        status IN ('SCHEDULED', 'CONFIRMED', 'WAITING', 'IN_CONSULTATION', 'COMPLETED', 'CANCELLED', 'NO_SHOW')
    ),
    ADD CONSTRAINT appointment_cancellation CHECK (
        (status = 'CANCELLED' AND cancelled_by IS NOT NULL AND cancelled_at IS NOT NULL
            AND cancellation_reason IS NOT NULL
            AND cancellation_reason IN ('PATIENT_REQUEST', 'DOCTOR_UNAVAILABLE', 'ADMINISTRATIVE', 'OTHER'))
        OR (status <> 'CANCELLED' AND cancelled_by IS NULL AND cancelled_at IS NULL AND cancellation_reason IS NULL)
    ),
    ADD CONSTRAINT appointment_doctor_no_overlap EXCLUDE USING gist (
        doctor_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (status <> 'CANCELLED'),
    ADD CONSTRAINT appointment_patient_no_overlap EXCLUDE USING gist (
        patient_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (status <> 'CANCELLED');

ALTER TABLE doctor_schedule_exceptions
    ADD COLUMN reason_code VARCHAR(24) NOT NULL DEFAULT 'TIME_BLOCK',
    ADD CONSTRAINT appointment_exception_reason CHECK (
        reason_code IN ('ABSENCE', 'VACATION', 'LEAVE', 'TIME_BLOCK', 'NON_WORKING_DAY')
    );

ALTER TABLE appointment_audit_events
    ADD COLUMN previous_value JSONB,
    ADD COLUMN new_value JSONB;

ALTER TABLE idempotency_records ADD COLUMN response JSONB;
