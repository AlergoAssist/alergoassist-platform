package com.alergoassist.patient.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface OutboxPort {

    record PatientAssigned(UUID eventId, Instant occurredAt, UUID correlationId, UUID patientId,
            UUID assignmentId, UUID doctorId, UUID previousDoctorId, UUID assignedBy) {
    }

    void append(PatientAssigned event);
}
