package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.domain.Consultation;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "consultations")
class ConsultationRow {
    @Id UUID id;
    @Column(name="appointment_id", nullable=false, unique=true) UUID appointmentId;
    @Column(name="patient_id", nullable=false) UUID patientId;
    @Column(name="doctor_id", nullable=false) UUID doctorId;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=16) Consultation.Status status;
    String reason; String symptoms; String observations; String diagnosis; String treatment; String recommendations;
    @Column(name="started_at", nullable=false) Instant startedAt; @Column(name="completed_at") Instant completedAt;
    @Column(name="created_at", nullable=false) Instant createdAt; @Column(name="updated_at", nullable=false) Instant updatedAt;
    @Version long version;
    protected ConsultationRow() {}
    ConsultationRow(Consultation c) { id=c.id(); appointmentId=c.appointmentId(); patientId=c.patientId(); doctorId=c.doctorId(); status=c.status(); reason=c.reason(); symptoms=c.symptoms(); observations=c.observations(); diagnosis=c.diagnosis(); treatment=c.treatment(); recommendations=c.recommendations(); startedAt=c.startedAt(); completedAt=c.completedAt(); createdAt=c.createdAt(); updatedAt=c.updatedAt(); version=c.version(); }
    Consultation domain() { return new Consultation(id, appointmentId, patientId, doctorId, status, reason, symptoms, observations, diagnosis, treatment, recommendations, startedAt, completedAt, createdAt, updatedAt, version); }
}
