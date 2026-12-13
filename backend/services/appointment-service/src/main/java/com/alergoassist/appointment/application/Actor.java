package com.alergoassist.appointment.application;

import com.alergoassist.appointment.domain.AppointmentFailure;
import java.util.Set;
import java.util.UUID;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.FORBIDDEN;

public record Actor(UUID id, Set<String> roles, UUID correlationId, String accessToken) {

    public UUID doctorScope() {
        if (roles.contains("ADMIN") || roles.contains("ASSISTANT")) {
            return null;
        }
        if (roles.contains("DOCTOR")) {
            return id;
        }
        throw denied();
    }

    public void requireDoctor(UUID doctorId) {
        UUID scope = doctorScope();
        if (scope != null && !scope.equals(doctorId)) {
            throw denied();
        }
    }

    public void requireAdmin() {
        if (!roles.contains("ADMIN")) {
            throw denied();
        }
    }

    private AppointmentFailure denied() {
        return new AppointmentFailure(FORBIDDEN, "Access denied.");
    }

    @Override
    public String toString() {
        return "Appointment actor";
    }
}
