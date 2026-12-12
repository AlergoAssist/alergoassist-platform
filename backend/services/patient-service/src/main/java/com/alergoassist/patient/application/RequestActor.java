package com.alergoassist.patient.application;

import java.util.Set;
import java.util.UUID;

public record RequestActor(UUID userId, Set<String> roles, Set<String> permissions, UUID correlationId) {

    public boolean canAssist(String permission) {
        return roles.contains("ASSISTANT") && permissions.contains(permission);
    }

    public boolean canAssignPatients() {
        return canAssist("PATIENT_ASSIGN") && permissions.contains("DOCTOR_VERIFY");
    }

    public boolean canReadPatients() {
        return permissions.contains("PATIENT_READ")
                && (roles.contains("ASSISTANT") || roles.contains("DOCTOR") || roles.contains("NURSE"));
    }

    public boolean canReadAppointmentContext() {
        return permissions.contains("PATIENT_APPOINTMENT_CONTEXT")
                && (roles.contains("ADMIN") || roles.contains("ASSISTANT") || roles.contains("DOCTOR"));
    }
}
