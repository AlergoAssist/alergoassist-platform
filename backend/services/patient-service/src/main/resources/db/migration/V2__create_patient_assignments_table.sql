CREATE TABLE patient_assignments (
    id UUID PRIMARY KEY,
    patient_id UUID NOT NULL REFERENCES patients (id),
    doctor_id UUID NOT NULL,
    assigned_by UUID NOT NULL,
    assigned_at TIMESTAMPTZ NOT NULL,
    assignment_reason VARCHAR(255),
    ended_at TIMESTAMPTZ,
    ended_by UUID,
    end_reason VARCHAR(255),
    CONSTRAINT ck_patient_assignments_closure CHECK (
        (ended_at IS NULL AND ended_by IS NULL AND end_reason IS NULL)
        OR (ended_at IS NOT NULL AND ended_by IS NOT NULL)
    ),
    CONSTRAINT ck_patient_assignments_timestamps CHECK (ended_at >= assigned_at)
);

CREATE UNIQUE INDEX uq_patient_assignments_open_patient
    ON patient_assignments (patient_id) WHERE ended_at IS NULL;

CREATE INDEX idx_patient_assignments_patient_history
    ON patient_assignments (patient_id, assigned_at DESC, id);

CREATE INDEX idx_patient_assignments_open_doctor
    ON patient_assignments (doctor_id, patient_id) WHERE ended_at IS NULL;
