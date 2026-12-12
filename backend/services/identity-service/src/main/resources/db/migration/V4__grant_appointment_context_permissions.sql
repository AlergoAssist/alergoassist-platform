INSERT INTO permissions (code, description)
VALUES ('PATIENT_APPOINTMENT_CONTEXT', 'Read patient context for appointments'),
       ('APPOINTMENT_DOCTOR_VERIFY', 'Verify an active doctor for appointments');

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name IN ('ADMIN', 'ASSISTANT', 'DOCTOR')
  AND p.code IN ('PATIENT_APPOINTMENT_CONTEXT', 'APPOINTMENT_DOCTOR_VERIFY');
