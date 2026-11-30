package com.alergoassist.patient.application;

import com.alergoassist.patient.application.port.out.AssignmentRepository;
import com.alergoassist.patient.application.port.out.AssignmentRepository.Assignment;
import com.alergoassist.patient.application.port.out.AssignmentRepository.History;
import com.alergoassist.patient.application.port.out.AuditPort;
import com.alergoassist.patient.application.port.out.AuditPort.Event;
import com.alergoassist.patient.application.port.out.DoctorVerification;
import com.alergoassist.patient.application.port.out.OutboxPort;
import com.alergoassist.patient.application.port.out.OutboxPort.PatientAssigned;
import com.alergoassist.patient.application.port.out.PatientRepository;
import com.alergoassist.patient.application.port.out.PatientRepository.ReadScope;
import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static com.alergoassist.patient.application.PatientFailure.Kind.CONFLICT;
import static com.alergoassist.patient.application.PatientFailure.Kind.FORBIDDEN;
import static com.alergoassist.patient.application.PatientFailure.Kind.NOT_FOUND;

@Service
public class AssignmentService {

    private static final Logger LOG = LoggerFactory.getLogger(AssignmentService.class);
    private static final ReadScope ASSISTANT_SCOPE = new ReadScope(true, null, false);

    public record Command(UUID doctorId, String reason, Long version) {
    }

    public record Result(Assignment assignment, long version) {
    }

    private record Change(Result result, boolean created) {
    }

    private final PatientRepository patients;
    private final AssignmentRepository assignments;
    private final DoctorVerification doctors;
    private final AuditPort audit;
    private final OutboxPort outbox;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public AssignmentService(PatientRepository patients, AssignmentRepository assignments, DoctorVerification doctors,
            AuditPort audit, OutboxPort outbox, TransactionTemplate transaction, Clock clock, MeterRegistry metrics) {
        this.patients = patients;
        this.assignments = assignments;
        this.doctors = doctors;
        this.audit = audit;
        this.outbox = outbox;
        this.transaction = transaction;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Transactional(propagation = Propagation.NEVER)
    public Result assign(UUID patientId, Command command, RequestActor actor, String accessToken) {
        if (!actor.canAssignPatients()) {
            throw forbidden();
        }
        if (command.doctorId() == null || command.version() == null || command.version() < 0) {
            throw new InvalidPatient("Doctor ID and a non-negative patient version are required.");
        }
        String reason = Patient.assignmentReason(command.reason());
        requireActive(patients.find(patientId, ASSISTANT_SCOPE).orElseThrow(AssignmentService::missing).patient());

        // Identity must respond before the write transaction acquires the patient row lock.
        doctors.requireEligible(command.doctorId(), accessToken, actor.correlationId());
        Change change = transaction.execute(status -> change(patientId, command, reason, actor));
        if (change.created()) {
            metrics.counter("patient.assignment.completed").increment();
            LOG.info("Patient assignment change committed");
        }
        return change.result();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public History history(UUID patientId, int page, int size, RequestActor actor) {
        if (!actor.canAssist("PATIENT_READ")) {
            throw forbidden();
        }
        PatientQuery.validatePage(page, size);
        patients.find(patientId, ASSISTANT_SCOPE).orElseThrow(AssignmentService::missing);
        return assignments.history(patientId, page, size);
    }

    private Change change(UUID patientId, Command command, String reason, RequestActor actor) {
        Patient patient = patients.findForChange(patientId).orElseThrow(AssignmentService::missing);
        requireActive(patient);
        var current = assignments.current(patientId);
        if (current.isPresent() && current.get().doctorId().equals(command.doctorId())) {
            return new Change(new Result(current.get(), patient.version()), false);
        }
        if (patient.version() != command.version()) {
            throw new PatientFailure(CONFLICT, "Patient version is stale.");
        }

        UUID previous = current.map(Assignment::doctorId).orElse(null);
        if (current.isPresent() && reason == null) {
            throw new InvalidPatient("A reason is required for reassignment.");
        }

        Instant now = clock.instant();
        if (current.isPresent() && now.isBefore(current.get().assignedAt())) {
            now = current.get().assignedAt();
        }
        Patient changed = patient.touch(actor.userId(), now);
        Instant occurred = changed.updatedAt();
        if (current.isPresent()) {
            assignments.closeCurrent(patientId, actor.userId(), occurred, reason);
        }

        Assignment created = new Assignment(UUID.randomUUID(), command.doctorId(), occurred, actor.userId(),
                reason, null, null, null);
        assignments.insert(patientId, created);
        Patient saved = patients.save(changed);
        Event event = previous == null ? Event.PATIENT_ASSIGNED : Event.PATIENT_REASSIGNED;
        audit.record(event, actor.userId(), patientId, actor.correlationId(), occurred);
        outbox.append(new PatientAssigned(UUID.randomUUID(), occurred, actor.correlationId(), patientId,
                created.id(), created.doctorId(), previous, actor.userId()));

        return new Change(new Result(created, saved.version()), true);
    }

    private static void requireActive(Patient patient) {
        if (patient.status() != PatientStatus.ACTIVE) {
            throw new PatientFailure(CONFLICT, "Patient must be active for assignment.");
        }
    }

    private static PatientFailure forbidden() {
        return new PatientFailure(FORBIDDEN, "Access denied.");
    }

    private static PatientFailure missing() {
        return new PatientFailure(NOT_FOUND, "Patient not found.");
    }
}
