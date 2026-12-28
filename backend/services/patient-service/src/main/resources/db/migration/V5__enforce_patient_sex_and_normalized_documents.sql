LOCK TABLE patients IN ACCESS EXCLUSIVE MODE;

CREATE FUNCTION normalize_patient_document(value text) RETURNS text
LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
RETURN upper(btrim(value, U&'\0009\000A\000B\000C\000D\0020\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000')
             COLLATE pg_catalog."und-x-icu");

DO $$
DECLARE
    incompatible_sex bigint;
    invalid_document bigint;
    conflicting_documents bigint;
BEGIN
    SELECT count(*) INTO incompatible_sex FROM patients
        WHERE sex NOT IN ('MALE', 'FEMALE', 'INTERSEX', 'UNKNOWN');
    SELECT count(*) INTO invalid_document FROM patients
        WHERE char_length(normalize_patient_document(document_number)) NOT BETWEEN 1 AND 30;
    SELECT count(*) INTO conflicting_documents FROM (
        SELECT document_type, normalize_patient_document(document_number)
        FROM patients
        GROUP BY document_type, normalize_patient_document(document_number)
        HAVING count(*) > 1
    ) conflicts;

    IF incompatible_sex > 0 OR invalid_document > 0 OR conflicting_documents > 0 THEN
        RAISE EXCEPTION
            'Patient migration requires review: % unsupported sex values, % invalid normalized documents, % colliding document groups',
            incompatible_sex, invalid_document, conflicting_documents;
    END IF;
END $$;

UPDATE patients
SET document_number = normalize_patient_document(document_number)
WHERE document_number <> normalize_patient_document(document_number);

ALTER TABLE patients
    ADD CONSTRAINT ck_patients_sex CHECK (sex IN ('MALE', 'FEMALE', 'INTERSEX', 'UNKNOWN')),
    ADD CONSTRAINT ck_patients_document_normalized CHECK (document_number = normalize_patient_document(document_number));
