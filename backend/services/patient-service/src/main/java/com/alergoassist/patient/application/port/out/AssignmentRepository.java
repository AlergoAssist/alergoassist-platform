package com.alergoassist.patient.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssignmentRepository {

    record Assignment(UUID id, UUID doctorId, Instant assignedAt, UUID assignedBy, String assignmentReason,
            Instant endedAt, UUID endedBy, String endReason) {
    }

    record History(List<Assignment> content, int page, int size, long totalElements, long totalPages) {
    }

    UUID currentDoctor(UUID patientId);

    Optional<Assignment> current(UUID patientId);

    void insert(UUID patientId, Assignment assignment);

    void closeCurrent(UUID patientId, UUID actor, Instant endedAt, String reason);

    History history(UUID patientId, int page, int size);
}
