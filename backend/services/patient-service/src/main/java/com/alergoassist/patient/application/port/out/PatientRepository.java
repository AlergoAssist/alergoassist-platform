package com.alergoassist.patient.application.port.out;

import com.alergoassist.patient.application.PatientQuery;
import com.alergoassist.patient.domain.model.Patient;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PatientRepository {

    record ReadScope(boolean assistant, UUID doctorId, boolean nurse) {
    }

    record Row(Patient patient, UUID doctorId) {
    }

    record Page(List<Row> content, long totalElements) {
    }

    Patient insert(Patient patient);

    Optional<Patient> findForChange(UUID id);

    Patient save(Patient patient);

    Optional<Row> find(UUID id, ReadScope scope);

    Page search(PatientQuery query, ReadScope scope);
}
