package com.alergoassist.patient.application;

import com.alergoassist.patient.application.port.out.AppointmentContextRepository;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.Context;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.Page;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.PatientName;
import com.alergoassist.patient.domain.model.InvalidPatient;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AppointmentContextService {

    private final AppointmentContextRepository repository;

    public AppointmentContextService(AppointmentContextRepository repository) {
        this.repository = repository;
    }

    public Context get(UUID id, RequestActor actor) {
        return repository.findAppointmentContext(id, scopedDoctor(actor))
                .orElseThrow(() -> new PatientFailure(PatientFailure.Kind.NOT_FOUND, "Patient context not found."));
    }

    public Page search(int page, int size, String search, RequestActor actor) {
        UUID doctor = scopedDoctor(actor);
        if (page > 10_000) {
            throw new InvalidPatient("Page must be at most 10000.");
        }
        return repository.searchAppointmentContexts(
                new PatientQuery(page, size, search, null, null, PatientQuery.SortField.LAST_NAME, false), doctor);
    }

    public void requireActiveForRescheduling(UUID patientId, RequestActor actor) {
        if (!repository.isActiveForRescheduling(patientId, scopedDoctor(actor))) {
            throw new PatientFailure(PatientFailure.Kind.NOT_FOUND, "Eligible patient not found.");
        }
    }

    public PatientName nameForAppointment(UUID patientId, RequestActor actor) {
        return repository.findNameForAppointment(patientId, scopedDoctor(actor))
                .orElseThrow(() -> new PatientFailure(PatientFailure.Kind.NOT_FOUND, "Patient name not found."));
    }

    private UUID scopedDoctor(RequestActor actor) {
        if (!actor.canReadAppointmentContext()) {
            throw new PatientFailure(PatientFailure.Kind.FORBIDDEN, "Access denied.");
        }
        return actor.roles().contains("ADMIN") || actor.roles().contains("ASSISTANT") ? null : actor.userId();
    }
}
