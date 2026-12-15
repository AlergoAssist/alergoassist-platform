package com.alergoassist.consultation.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface AuditStore {
    void append(UUID consultationId, UUID actorId, String action, Instant occurredAt, UUID correlationId);
}
