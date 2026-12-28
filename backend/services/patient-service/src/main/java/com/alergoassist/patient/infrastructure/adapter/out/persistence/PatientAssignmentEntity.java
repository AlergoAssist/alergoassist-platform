package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.port.out.AssignmentRepository.Assignment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "patient_assignments")
class PatientAssignmentEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "patient_id", nullable = false)
    private UUID patientId;

    @Column(name = "doctor_id", nullable = false)
    private UUID doctorId;

    @Column(name = "assigned_by", nullable = false)
    private UUID assignedBy;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "assignment_reason", length = 255)
    private String assignmentReason;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "ended_by")
    private UUID endedBy;

    @Column(name = "end_reason", length = 255)
    private String endReason;

    protected PatientAssignmentEntity() {
    }

    PatientAssignmentEntity(UUID patientId, Assignment assignment) {
        id = assignment.id();
        this.patientId = patientId;
        doctorId = assignment.doctorId();
        assignedBy = assignment.assignedBy();
        assignedAt = assignment.assignedAt();
        assignmentReason = assignment.assignmentReason();
    }

    Assignment toAssignment() {
        return new Assignment(id, doctorId, assignedAt, assignedBy, assignmentReason, endedAt, endedBy, endReason);
    }
}
