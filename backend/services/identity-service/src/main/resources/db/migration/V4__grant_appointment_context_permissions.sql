INSERT INTO permissions (code, description)
VALUES
    ('PATIENT_APPOINTMENT_CONTEXT', 'Read patient context required for appointment workflows'),
    ('APPOINTMENT_DOCTOR_VERIFY', 'Verify doctors for appointment workflows')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
JOIN permissions p ON p.code IN ('PATIENT_APPOINTMENT_CONTEXT', 'APPOINTMENT_DOCTOR_VERIFY')
WHERE r.name IN ('ADMIN', 'ASSISTANT', 'DOCTOR')
ON CONFLICT DO NOTHING;
