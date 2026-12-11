package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.application.port.out.AuditStore;
import com.alergoassist.identity.domain.model.AuditEvent;
import java.sql.Timestamp;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PostgresAuditStore implements AuditStore {
    private final JdbcClient jdbc;

    PostgresAuditStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void writeAudit(AuditEvent event) {
        jdbc.sql("""
                INSERT INTO audit_events (actor_user_id, event_type, resource_type, resource_id, description,
                                          ip_address, correlation_id, occurred_at)
                VALUES ((SELECT id FROM users WHERE id = :actorId), :type, :resource, :resourceId, :description, CAST(:ip AS inet), :correlation, :now)
                """).param("actorId", event.actorId()).param("type", event.type().name())
                .param("resource", event.resourceType()).param("resourceId", event.resourceId())
                .param("description", event.description()).param("ip", event.ipAddress())
                .param("correlation", event.correlationId()).param("now", Timestamp.from(event.occurredAt())).update();
    }
}
