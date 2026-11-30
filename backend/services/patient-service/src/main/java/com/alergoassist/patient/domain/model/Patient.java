package com.alergoassist.patient.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record Patient(UUID id, PatientDetails details, PatientStatus status,
        UUID createdBy, UUID updatedBy, Instant createdAt, Instant updatedAt, long version) {

    private static final ZoneId CLINIC_ZONE = ZoneId.of("America/Guayaquil");

    public static Patient register(PatientDetails details, UUID actor, Instant now) {
        Instant timestamp = now.truncatedTo(ChronoUnit.MICROS);
        return new Patient(UUID.randomUUID(), details.validated(clinicDate(now)), PatientStatus.ACTIVE,
                actor, actor, timestamp, timestamp, 0);
    }

    public Patient update(PatientDetails replacement, UUID actor, Instant now) {
        return new Patient(id, replacement.validated(clinicDate(now)), status, createdBy, actor,
                createdAt, nextUpdate(now), version);
    }

    public Patient changeStatus(PatientStatus target, UUID actor, Instant now) {
        return new Patient(id, details, target, createdBy, actor, createdAt, nextUpdate(now), version);
    }

    public Patient touch(UUID actor, Instant now) {
        return changeStatus(status, actor, now);
    }

    public static String assignmentReason(String reason) {
        return PatientDetails.optional(reason, 255, "Assignment reason");
    }

    public static String statusReason(PatientStatus target, String reason) {
        if (target == null) {
            throw new InvalidPatient("Status is required.");
        }
        return PatientDetails.required(reason, 255, "Status reason");
    }

    private Instant nextUpdate(Instant now) {
        Instant timestamp = now.truncatedTo(ChronoUnit.MICROS);
        return timestamp.isAfter(updatedAt) ? timestamp : updatedAt.plus(1, ChronoUnit.MICROS);
    }

    private static LocalDate clinicDate(Instant instant) {
        return LocalDate.ofInstant(instant, CLINIC_ZONE);
    }
}
