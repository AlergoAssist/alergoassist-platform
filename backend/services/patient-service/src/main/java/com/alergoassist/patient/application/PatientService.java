package com.alergoassist.patient.application;

import com.alergoassist.patient.application.port.out.AssignmentRepository;
import com.alergoassist.patient.application.port.out.AuditPort;
import com.alergoassist.patient.application.port.out.AuditPort.Event;
import com.alergoassist.patient.application.port.out.PatientRepository;
import com.alergoassist.patient.application.port.out.PatientRepository.ReadScope;
import com.alergoassist.patient.application.port.out.PatientRepository.Row;
import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.alergoassist.patient.application.PatientFailure.Kind.CONFLICT;
import static com.alergoassist.patient.application.PatientFailure.Kind.FORBIDDEN;
import static com.alergoassist.patient.application.PatientFailure.Kind.NOT_FOUND;

@Service
public class PatientService {

    public enum Projection { ADMINISTRATIVE, CLINICAL, BASIC }

    public record View(Patient patient, UUID doctorId, Projection projection) {
    }

    public record Page(List<View> content, int page, int size, long totalElements, long totalPages) {
    }

    private final PatientRepository patients;
    private final AssignmentRepository assignments;
    private final AuditPort audit;
    private final Clock clock;

    public PatientService(PatientRepository patients, AssignmentRepository assignments, AuditPort audit, Clock clock) {
        this.patients = patients;
        this.assignments = assignments;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public View register(PatientDetails details, RequestActor actor) {
        requireAssistant(actor, "PATIENT_CREATE");
        Patient patient = patients.insert(Patient.register(details, actor.userId(), clock.instant()));
        audit(Event.PATIENT_CREATED, patient.id(), actor);
        return administrative(patient, null);
    }

    @Transactional(readOnly = true)
    public View get(UUID id, RequestActor actor) {
        ReadScope scope = readScope(actor);
        return project(patients.find(id, scope).orElseThrow(PatientService::missing), scope);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page search(PatientQuery query, RequestActor actor) {
        ReadScope scope = readScope(actor);
        if (query.doctorId() != null && !scope.assistant()) {
            throw forbidden();
        }
        PatientRepository.Page page = patients.search(query, scope);
        long count = page.totalElements();
        return new Page(page.content().stream().map(row -> project(row, scope)).toList(), query.page(), query.size(),
                count, Math.ceilDiv(count, query.size()));
    }

    @Transactional
    public View update(UUID id, PatientDetails details, Long version, RequestActor actor) {
        Patient current = forChange(id, version, actor);
        Patient patient = patients.save(current.update(details, actor.userId(), clock.instant()));
        audit(Event.PATIENT_UPDATED, id, actor);
        return administrative(patient, assignments.currentDoctor(id));
    }

    @Transactional
    public View changeStatus(UUID id, PatientStatus status, String reason, Long version, RequestActor actor) {
        Patient current = forChange(id, version, actor);
        String explanation = Patient.statusReason(status, reason);
        if (status == current.status()) {
            return administrative(current, assignments.currentDoctor(id));
        }

        Instant now = clock.instant();
        Patient patient = patients.save(current.changeStatus(status, actor.userId(), now));
        if (status == PatientStatus.INACTIVE) {
            assignments.closeCurrent(id, actor.userId(), patient.updatedAt(), explanation);
        }
        audit(status == PatientStatus.ACTIVE ? Event.PATIENT_ACTIVATED : Event.PATIENT_DEACTIVATED, id, actor);
        return administrative(patient, assignments.currentDoctor(id));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDenial(RequestActor actor) {
        audit(Event.ACCESS_DENIED, null, actor);
    }

    private Patient forChange(UUID id, Long version, RequestActor actor) {
        requireAssistant(actor, "PATIENT_UPDATE");
        if (version == null || version < 0) {
            throw new InvalidPatient("A non-negative patient version is required.");
        }
        Patient current = patients.findForChange(id).orElseThrow(PatientService::missing);
        if (current.version() != version) {
            throw new PatientFailure(CONFLICT, "Patient version is stale.");
        }
        return current;
    }

    private ReadScope readScope(RequestActor actor) {
        boolean assistant = actor.canAssist("PATIENT_READ");
        UUID doctorId = actor.roles().contains("DOCTOR") ? actor.userId() : null;
        boolean nurse = actor.roles().contains("NURSE");
        if (!actor.canReadPatients()) {
            throw forbidden();
        }
        return new ReadScope(assistant, doctorId, nurse);
    }

    private View project(Row row, ReadScope scope) {
        if (scope.assistant()) {
            return administrative(row.patient(), row.doctorId());
        }
        Projection projection = scope.doctorId() != null && scope.doctorId().equals(row.doctorId())
                ? Projection.CLINICAL : Projection.BASIC;
        return new View(row.patient(), row.doctorId(), projection);
    }

    private View administrative(Patient patient, UUID doctorId) {
        return new View(patient, doctorId, Projection.ADMINISTRATIVE);
    }

    private void requireAssistant(RequestActor actor, String permission) {
        if (!actor.canAssist(permission)) {
            throw forbidden();
        }
    }

    private void audit(Event event, UUID patientId, RequestActor actor) {
        audit.record(event, actor.userId(), patientId, actor.correlationId(), clock.instant());
    }

    private static PatientFailure forbidden() {
        return new PatientFailure(FORBIDDEN, "Access denied.");
    }

    private static PatientFailure missing() {
        return new PatientFailure(NOT_FOUND, "Patient not found.");
    }
}
