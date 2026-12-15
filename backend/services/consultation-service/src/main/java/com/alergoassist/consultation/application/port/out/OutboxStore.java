package com.alergoassist.consultation.application.port.out;

import com.alergoassist.consultation.domain.Consultation;
import java.time.Instant;
import java.util.UUID;

public interface OutboxStore {
    void appendCompleted(Consultation consultation, UUID correlationId, Instant occurredAt);
}
