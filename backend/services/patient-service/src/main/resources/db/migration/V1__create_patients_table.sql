CREATE TABLE patients (
    id UUID PRIMARY KEY,
    document_type VARCHAR(20) NOT NULL,
    document_number VARCHAR(30) NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name VARCHAR(100) NOT NULL,
    birth_date DATE NOT NULL,
    sex VARCHAR(20) NOT NULL,
    email VARCHAR(254),
    phone VARCHAR(30),
    address VARCHAR(255),
    emergency_contact_name VARCHAR(150),
    emergency_contact_phone VARCHAR(30),
    guardian_name VARCHAR(150),
    guardian_phone VARCHAR(30),
    status VARCHAR(20) NOT NULL,
    created_by UUID NOT NULL,
    updated_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_patients_document UNIQUE (document_type, document_number),
    CONSTRAINT ck_patients_document_type CHECK (document_type IN ('NATIONAL_ID', 'PASSPORT', 'OTHER')),
    CONSTRAINT ck_patients_document_number CHECK (
        document_number <> '' AND document_number = btrim(document_number)
    ),
    CONSTRAINT ck_patients_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    CONSTRAINT ck_patients_required_text CHECK (
        btrim(first_name) <> '' AND btrim(last_name) <> '' AND btrim(sex) <> ''
    ),
    CONSTRAINT ck_patients_version CHECK (version >= 0),
    CONSTRAINT ck_patients_timestamps CHECK (updated_at >= created_at)
);

CREATE INDEX idx_patients_last_name_id ON patients (last_name, id);
CREATE INDEX idx_patients_status_last_name_id ON patients (status, last_name, id);
