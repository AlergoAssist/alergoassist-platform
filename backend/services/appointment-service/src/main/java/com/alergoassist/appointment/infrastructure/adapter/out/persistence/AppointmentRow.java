package com.alergoassist.appointment.infrastructure.adapter.out.persistence;

import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Appointment.CancellationReason;
import com.alergoassist.appointment.domain.Appointment.Status;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "appointments")
class AppointmentRow {

    @Id private UUID id;
    @Column(name = "patient_id", nullable = false) private UUID patientId;
    @Column(name = "doctor_id", nullable = false) private UUID doctorId;
    @Column(name = "assignment_id", nullable = false) private UUID assignmentId;
    @Column(name = "starts_at", nullable = false) private Instant startAt;
    @Column(name = "ends_at", nullable = false) private Instant endAt;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24) private Status status;
    @Version private long version;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "cancelled_by") private UUID cancelledBy;
    @Column(name = "cancelled_at") private Instant cancelledAt;
    @Enumerated(EnumType.STRING) @Column(name = "cancellation_reason", length = 24) private CancellationReason reasonCode;

    protected AppointmentRow() {}

    AppointmentRow(Appointment appointment) {
        id = appointment.id();
        patientId = appointment.patientId();
        doctorId = appointment.doctorId();
        assignmentId = appointment.assignmentId();
        startAt = appointment.startAt();
        endAt = appointment.endAt();
        status = appointment.status();
        version = appointment.version();
        createdAt = appointment.createdAt();
        cancelledBy = appointment.cancelledBy();
        cancelledAt = appointment.cancelledAt();
        reasonCode = appointment.reasonCode();
    }

    Appointment toDomain() {
        return new Appointment(id, patientId, doctorId, assignmentId, startAt, endAt, status, version,
                createdAt, cancelledBy, cancelledAt, reasonCode);
    }
}
