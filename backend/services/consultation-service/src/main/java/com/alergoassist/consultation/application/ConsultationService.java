package com.alergoassist.consultation.application;

import com.alergoassist.consultation.application.port.out.AppointmentGateway;
import com.alergoassist.consultation.application.port.out.ConsultationStore;
import com.alergoassist.consultation.application.port.out.OutboxStore;
import com.alergoassist.consultation.application.port.out.AuditStore;
import com.alergoassist.consultation.application.port.out.ConsultationOperationStore;
import com.alergoassist.consultation.domain.Consultation;
import com.alergoassist.consultation.domain.ConsultationFailure;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ConsultationService {
    private final ConsultationStore consultations;
    private final OutboxStore outbox;
    private final AppointmentGateway appointments;
    private final Clock clock;
    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final ConsultationOperationStore operations;
    private final AuditStore audit;

    public ConsultationService(ConsultationStore consultations, OutboxStore outbox, AppointmentGateway appointments,
                               ConsultationOperationStore operations, AuditStore audit, Clock clock,
                               org.springframework.transaction.PlatformTransactionManager transactions) {
        this.consultations = consultations; this.outbox = outbox; this.appointments = appointments; this.operations = operations; this.audit = audit; this.clock = clock;
        this.write = new TransactionTemplate(transactions);
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
    }

    public Consultation createDraft(UUID appointmentId, Consultation.Fields fields, Actor actor) {
        var existing = read.execute(status -> consultations.findByAppointment(appointmentId));
        if (existing.isPresent()) {
            actor.requireClinicalAccess(existing.get().doctorId());
            write.execute(status -> { operations.succeeded("CREATE:" + appointmentId, existing.get().id(), clock.instant()); return null; });
            return existing.get();
        }
        var appointment = appointments.get(appointmentId, actor);
        actor.requireClinicalWrite(appointment.doctorId());
        if (!appointment.status().equals("WAITING") && !appointment.status().equals("IN_CONSULTATION"))
            throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Appointment is not ready for consultation.");
        var operation = write.execute(status -> operations.ensureCreate(appointmentId, clock.instant()));
        try {
            if (appointment.status().equals("WAITING")) appointments.changeStatus(appointmentId, "IN_CONSULTATION", appointment.version(), actor);
        } catch (RuntimeException failure) {
            write.execute(status -> { operations.failed(operation.key(), "APPOINTMENT_TRANSITION", clock.instant().plusSeconds(30), clock.instant()); return null; });
            throw failure;
        }
        Instant now = clock.instant();
        return write.execute(status -> {
            var again = consultations.findByAppointment(appointmentId);
            if (again.isPresent()) { actor.requireClinicalAccess(again.get().doctorId()); return again.get(); }
            var created = consultations.insert(new Consultation(UUID.randomUUID(), appointmentId, appointment.patientId(), appointment.doctorId(),
                    Consultation.Status.DRAFT, fields.reason(), fields.symptoms(), fields.observations(), fields.diagnosis(),
                    fields.treatment(), fields.recommendations(), now, null, now, now, 0));
            audit.append(created.id(), actor.id(), "CONSULTATION_CREATED", now, actor.correlationId());
            operations.succeeded(operation.key(), created.id(), now);
            return created;
        });
    }

    public Consultation get(UUID id, Actor actor) {
        var value = read.execute(status -> consultations.find(id)).orElseThrow(() -> new ConsultationFailure(ConsultationFailure.Kind.NOT_FOUND, "Consultation not found."));
        actor.requireClinicalAccess(value.doctorId()); return value;
    }

    public Consultation updateDraft(UUID id, long version, Consultation.Fields fields, Actor actor) {
        if (version < 0) throw new ConsultationFailure(ConsultationFailure.Kind.INVALID, "Version must not be negative.");
        var current = get(id, actor);
        actor.requireClinicalWrite(current.doctorId());
        var changed = current.update(fields, clock.instant());
        return write.execute(status -> { var result = consultations.update(changed, version); audit.append(result.id(), actor.id(), "CONSULTATION_UPDATED", result.updatedAt(), actor.correlationId()); return result; });
    }

    public Consultation complete(UUID id, long version, Consultation.Fields fields, Actor actor) {
        if (version < 0) throw new ConsultationFailure(ConsultationFailure.Kind.INVALID, "Version must not be negative.");
        var current = get(id, actor);
        actor.requireClinicalWrite(current.doctorId());
        var operation = write.execute(status -> operations.ensureComplete(id, current.appointmentId(), clock.instant()));
        if (current.status() == Consultation.Status.COMPLETED) {
            finishAppointment(current, actor);
            write.execute(status -> { operations.succeeded(operation.key(), current.id(), clock.instant()); return null; });
            return current;
        }
        var completed = current.complete(fields, clock.instant());
        Consultation stored;
        try {
            var appointment = appointments.get(current.appointmentId(), actor);
            if (appointment.status().equals("IN_CONSULTATION")) appointments.changeStatus(current.appointmentId(), "COMPLETED", appointment.version(), actor);
            else if (!appointment.status().equals("COMPLETED")) throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Appointment is not in consultation.");
            stored = write.execute(status -> { var result = consultations.update(completed, version); outbox.appendCompleted(result, actor.correlationId(), result.completedAt()); audit.append(result.id(), actor.id(), "CONSULTATION_COMPLETED", result.completedAt(), actor.correlationId()); operations.succeeded(operation.key(), result.id(), result.updatedAt()); return result; });
        } catch (RuntimeException failure) {
            write.execute(status -> { operations.failed(operation.key(), "COMPLETION_PENDING", clock.instant().plusSeconds(30), clock.instant()); return null; });
            throw failure;
        }
        return stored;
    }

    private void finishAppointment(Consultation consultation, Actor actor) {
        try {
            var appointment = appointments.get(consultation.appointmentId(), actor);
            if (appointment.status().equals("COMPLETED")) return;
            if (!appointment.status().equals("IN_CONSULTATION")) throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Appointment is not in consultation.");
            appointments.changeStatus(consultation.appointmentId(), "COMPLETED", appointment.version(), actor);
        } catch (ConsultationFailure failure) { throw failure; }
        catch (RuntimeException failure) { throw new ConsultationFailure(ConsultationFailure.Kind.DEPENDENCY, "Appointment completion requires a safe retry."); }
    }
}
