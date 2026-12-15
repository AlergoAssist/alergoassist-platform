package com.alergoassist.consultation.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ConsultationOperationStore {
    record Operation(UUID id, String key, String type, UUID appointmentId, UUID consultationId, String desiredStatus,
                     String status, int attempts, Instant availableAt, String lastError) {}
    Optional<Operation> find(String key);
    Operation ensureCreate(UUID appointmentId, Instant now);
    Operation ensureComplete(UUID consultationId, UUID appointmentId, Instant now);
    void succeeded(String key, UUID consultationId, Instant now);
    void failed(String key, String error, Instant availableAt, Instant now);
}
