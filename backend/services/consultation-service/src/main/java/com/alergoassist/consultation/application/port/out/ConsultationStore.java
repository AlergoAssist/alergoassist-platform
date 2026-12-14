package com.alergoassist.consultation.application.port.out;

import com.alergoassist.consultation.domain.Consultation;
import java.util.Optional;
import java.util.UUID;

public interface ConsultationStore {
    Optional<Consultation> find(UUID id);
    Optional<Consultation> findByAppointment(UUID appointmentId);
    Consultation insert(Consultation consultation);
    Consultation update(Consultation consultation, long expectedVersion);
}
