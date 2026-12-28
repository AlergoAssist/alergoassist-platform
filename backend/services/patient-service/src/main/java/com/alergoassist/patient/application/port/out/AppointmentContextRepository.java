package com.alergoassist.patient.application.port.out;

import com.alergoassist.patient.application.PatientQuery;
import com.alergoassist.patient.domain.model.PatientStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppointmentContextRepository {

    record Context(UUID patientId, String firstName, String lastName, PatientStatus patientStatus, UUID doctorId,
                   UUID assignmentId) {}

    record Page(List<Context> content, int page, int size, long totalElements, long totalPages) {}

    record PatientName(UUID patientId, String firstName, String lastName) {}

    Optional<Context> findAppointmentContext(UUID patientId, UUID scopedDoctorId);

    boolean isActiveForRescheduling(UUID patientId, UUID scopedDoctorId);

    Optional<PatientName> findNameForAppointment(UUID patientId, UUID scopedDoctorId);

    Page searchAppointmentContexts(PatientQuery query, UUID scopedDoctorId);
}
