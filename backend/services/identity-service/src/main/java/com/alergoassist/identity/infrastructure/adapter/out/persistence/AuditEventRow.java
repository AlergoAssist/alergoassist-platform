package com.alergoassist.identity.infrastructure.adapter.out.persistence;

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
class AuditEventRow {
    @Id UUID id;
    UUID actorUserId;
    @Column(length = 50, nullable = false) String eventType;
    @Column(length = 50) String resourceType;
    UUID resourceId;
    @Column(length = 500) String description;
    @JdbcTypeCode(SqlTypes.INET) InetAddress ipAddress;
    UUID correlationId;
    @Column(nullable = false) Instant occurredAt;

    protected AuditEventRow() {}
}
