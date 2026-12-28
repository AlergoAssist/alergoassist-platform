ALTER TABLE sessions
    ADD COLUMN transport VARCHAR(10) NOT NULL DEFAULT 'WEB',
    ADD CONSTRAINT chk_sessions_transport CHECK (transport IN ('WEB', 'NATIVE'));

-- Existing sessions predate transport binding and token reuse detection.
UPDATE sessions SET revoked_at = GREATEST(CURRENT_TIMESTAMP, created_at)
WHERE revoked_at IS NULL;

CREATE TABLE consumed_refresh_tokens (
    token_hash VARCHAR(255) PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES sessions(id) ON DELETE CASCADE
);

CREATE INDEX idx_consumed_refresh_tokens_session_id ON consumed_refresh_tokens(session_id);

ALTER TABLE audit_events ADD COLUMN correlation_id UUID;

-- Accounts created before the service enforced role assignment cannot stay active without a role.
UPDATE users u SET status = 'INACTIVE', updated_at = CURRENT_TIMESTAMP
WHERE u.status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM user_roles ur WHERE ur.user_id = u.id);

-- Clinical and patient permissions require an explicitly assigned role.
DELETE FROM role_permissions rp
USING roles r, permissions p
WHERE rp.role_id = r.id AND rp.permission_id = p.id AND r.name = 'ADMIN'
  AND p.code IN ('PATIENT_CREATE', 'PATIENT_READ', 'PATIENT_UPDATE', 'PATIENT_ASSIGN');
