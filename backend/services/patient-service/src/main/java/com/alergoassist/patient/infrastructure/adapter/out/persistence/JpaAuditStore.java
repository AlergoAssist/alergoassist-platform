package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.port.out.AuditPort;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class JpaAuditStore implements AuditPort {

    private final EntityManager entities;

    JpaAuditStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public void record(Event event, UUID actor, UUID patientId, UUID correlationId, Instant occurredAt) {
        entities.persist(new AuditEventEntity(event.name(), event.description(), actor, patientId, correlationId, occurredAt));
    }
}
