package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.application.port.out.AuditStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAudit implements AuditStore {
    private final JdbcTemplate jdbc;
    PostgresAudit(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public void append(UUID consultationId, UUID actorId, String action, Instant occurredAt, UUID correlationId) {
        jdbc.update("INSERT INTO consultation_audit (id, consultation_id, actor_id, action, occurred_at, correlation_id) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),consultationId,actorId,action,Timestamp.from(occurredAt),correlationId);
    }
}
