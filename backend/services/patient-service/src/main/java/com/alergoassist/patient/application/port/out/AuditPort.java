package com.alergoassist.patient.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface AuditPort {

    enum Event {
        PATIENT_CREATED("Patient registered."),
        PATIENT_UPDATED("Patient demographics updated."),
        PATIENT_ACTIVATED("Patient activated."),
        PATIENT_DEACTIVATED("Patient deactivated."),
        PATIENT_ASSIGNED("Doctor assigned to patient."),
        PATIENT_REASSIGNED("Patient reassigned to another doctor."),
        ACCESS_DENIED("Patient Service access denied.");

        private final String description;

        Event(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    void record(Event event, UUID actor, UUID patientId, UUID correlationId, Instant occurredAt);
}
