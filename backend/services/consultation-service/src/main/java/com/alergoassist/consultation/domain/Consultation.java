package com.alergoassist.consultation.domain;

import java.time.Instant;
import java.util.UUID;

public record Consultation(UUID id, UUID appointmentId, UUID patientId, UUID doctorId, Status status,
                           String reason, String symptoms, String observations, String diagnosis,
                           String treatment, String recommendations, Instant startedAt, Instant completedAt,
                           Instant createdAt, Instant updatedAt, long version) {
    public enum Status { DRAFT, COMPLETED }
    public Consultation update(Fields fields, Instant now) {
        if (status != Status.DRAFT) throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Completed consultations cannot be modified.");
        return new Consultation(id, appointmentId, patientId, doctorId, status, fields.reason(), fields.symptoms(), fields.observations(),
                fields.diagnosis(), fields.treatment(), fields.recommendations(), startedAt, null, createdAt, now, version + 1);
    }
    public Consultation complete(Fields fields, Instant now) {
        if (status != Status.DRAFT) throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Consultation is already completed.");
        return new Consultation(id, appointmentId, patientId, doctorId, Status.COMPLETED, fields.reason(), fields.symptoms(), fields.observations(),
                fields.diagnosis(), fields.treatment(), fields.recommendations(), startedAt, now, createdAt, now, version + 1);
    }
    public record Fields(String reason, String symptoms, String observations, String diagnosis, String treatment, String recommendations) {
        public Fields {
            validate(reason, "reason"); validate(symptoms, "symptoms"); validate(observations, "observations");
            validate(diagnosis, "diagnosis"); validate(treatment, "treatment"); validate(recommendations, "recommendations");
        }
        private static void validate(String value, String name) {
            if (value != null && value.length() > 4000) throw new ConsultationFailure(ConsultationFailure.Kind.INVALID, name + " exceeds the maximum length.");
        }
    }
}
