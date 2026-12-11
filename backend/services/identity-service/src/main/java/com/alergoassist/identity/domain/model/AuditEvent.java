package com.alergoassist.identity.domain.model;

import java.time.Instant;
import java.util.UUID;

public record AuditEvent(UUID actorId, AuditEventType type, String resourceType, UUID resourceId,
                         String description, String ipAddress, UUID correlationId, Instant occurredAt) {}
