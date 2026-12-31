package com.alergoassist.patient.application.port.out;

import java.util.Optional;
import java.util.UUID;

public interface NotificationContactRepository {
    Optional<String> activeEmail(UUID patientId);
}
