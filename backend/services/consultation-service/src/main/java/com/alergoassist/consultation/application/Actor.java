package com.alergoassist.consultation.application;

import java.util.Set;
import java.util.UUID;

public record Actor(UUID id, Set<String> roles, String accessToken, UUID correlationId) {
    public boolean admin() { return roles.contains("ADMIN"); }
    public boolean doctor() { return roles.contains("DOCTOR"); }
    public void requireClinicalRead(UUID responsibleDoctor) {
        if (!admin() && (!doctor() || !id.equals(responsibleDoctor)))
            throw forbidden();
    }
    public void requireClinicalWrite(UUID responsibleDoctor) {
        if (!doctor() || !id.equals(responsibleDoctor))
            throw forbidden();
    }
    private com.alergoassist.consultation.domain.ConsultationFailure forbidden() {
        return new com.alergoassist.consultation.domain.ConsultationFailure(
                com.alergoassist.consultation.domain.ConsultationFailure.Kind.FORBIDDEN, "Access denied.");
    }
    public void requireClinicalAccess(UUID responsibleDoctor) {
        requireClinicalRead(responsibleDoctor);
    }
}
