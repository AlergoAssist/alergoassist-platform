
-- =====================================================
-- AlergoAssist - Identity Service
-- V2: Seed initial roles and permissions
-- =====================================================

-- 1. Initial roles
INSERT INTO roles (name, description)
VALUES
    ('ADMIN', 'System Administrator'),
    ('DOCTOR', 'Allergy Specialist'),
    ('ASSISTANT', 'Administrative Assistant'),
    ('NURSE', 'Nursing Professional');

-- 2. Initial permissions
INSERT INTO permissions (code, description)
VALUES
    ('USER_CREATE', 'Create user accounts'),
    ('USER_READ', 'Read user information'),
    ('USER_UPDATE', 'Update user information'),
    ('USER_STATUS_UPDATE', 'Activate or deactivate users'),
    ('ROLE_READ', 'Read system roles'),
    ('ROLE_ASSIGN', 'Assign roles to users'),
    ('PERMISSION_READ', 'Read system permissions'),
    ('DOCTOR_LIST', 'List active doctors'),
    ('DOCTOR_VERIFY', 'Verify active doctors'),
    ('PATIENT_CREATE', 'Register patients'),
    ('PATIENT_READ', 'Read authorized patient information'),
    ('PATIENT_UPDATE', 'Update administrative patient information'),
    ('PATIENT_ASSIGN', 'Assign patients to doctors');

-- 3. Administrator permissions
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name = 'ADMIN';

-- 4. Doctor permissions
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name = 'DOCTOR'
  AND p.code IN (
      'PATIENT_READ'
  );

-- 5. Administrative assistant permissions
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name = 'ASSISTANT'
  AND p.code IN (
      'DOCTOR_LIST',
      'DOCTOR_VERIFY',
      'PATIENT_CREATE',
      'PATIENT_READ',
      'PATIENT_UPDATE',
      'PATIENT_ASSIGN'
  );

-- 6. Nursing professional permissions
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name = 'NURSE'
  AND p.code IN (
      'PATIENT_READ'
  );
