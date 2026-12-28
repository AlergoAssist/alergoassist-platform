package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.net.InetAddress;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "audit_events")
class AuditEventEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "event_type", nullable = false, length = 50)
    private String eventType;

    @Column(name = "resource_type", nullable = false, length = 50)
    private String resourceType;

    @Column(name = "resource_id")
    private UUID resourceId;

    @Column(name = "description", length = 500)
    private String description;

    @JdbcTypeCode(SqlTypes.INET)
    @Column(name = "ip_address")
    private InetAddress ipAddress;

    @Column(name = "correlation_id", nullable = false)
    private UUID correlationId;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected AuditEventEntity() {
    }

    AuditEventEntity(String eventType, String description, UUID actor, UUID patientId, UUID correlationId, Instant occurredAt) {
        this.id = UUID.randomUUID();
        this.eventType = eventType;
        this.actorUserId = actor;
        this.resourceType = "PATIENT";
        this.resourceId = patientId;
        this.description = description;
        this.correlationId = correlationId;
        this.occurredAt = occurredAt;
    }
}
