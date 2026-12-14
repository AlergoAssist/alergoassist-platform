package com.alergoassist.consultation.application;

import java.util.Set;
import java.util.UUID;

public record Actor(UUID id, Set<String> roles, String accessToken, UUID correlationId) {
    public boolean admin() { return roles.contains("ADMIN"); }
    public boolean doctor() { return roles.contains("DOCTOR"); }
    public void requireClinicalAccess(UUID responsibleDoctor) {
        if (!admin() && (!doctor() || !id.equals(responsibleDoctor)))
            throw new com.alergoassist.consultation.domain.ConsultationFailure(
                    com.alergoassist.consultation.domain.ConsultationFailure.Kind.FORBIDDEN, "Access denied.");
    }
}
