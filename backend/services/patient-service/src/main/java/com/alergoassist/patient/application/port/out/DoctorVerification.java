package com.alergoassist.patient.application.port.out;

import java.util.UUID;

public interface DoctorVerification {
    void requireEligible(UUID doctorId, String accessToken, UUID correlationId);
}
