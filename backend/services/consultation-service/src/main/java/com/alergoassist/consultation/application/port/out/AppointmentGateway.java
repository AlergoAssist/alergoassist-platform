package com.alergoassist.consultation.application.port.out;

import com.alergoassist.consultation.application.Actor;
import java.time.Instant;
import java.util.UUID;

public interface AppointmentGateway {
    record Appointment(UUID id, UUID patientId, UUID doctorId, UUID assignmentId, Instant startAt, Instant endAt,
                       String status, long version) {}
    Appointment get(UUID id, Actor actor);
    Appointment changeStatus(UUID id, String status, long version, Actor actor);
}
