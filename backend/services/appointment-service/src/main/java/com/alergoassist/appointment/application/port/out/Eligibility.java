package com.alergoassist.appointment.application.port.out;

import com.alergoassist.appointment.application.Actor;
import java.util.List;
import java.util.UUID;

public interface Eligibility {

    record PatientAssignment(UUID doctorId, UUID assignmentId) {}

    record PatientName(UUID patientId, String firstName, String lastName) {}
    record DoctorName(UUID doctorId, String firstName, String lastName) {}

    record PatientOption(UUID patientId, String firstName, String lastName, UUID doctorId) {}

    record PatientOptions(List<PatientOption> content, int page, int size, long totalElements, long totalPages) {}

    PatientAssignment currentAssignment(UUID patientId, Actor actor);

    PatientOptions searchPatients(String search, int page, Actor actor);

    PatientName patientName(UUID patientId, Actor actor);

    void requireActivePatient(UUID patientId, Actor actor);

    void requireActiveDoctor(UUID doctorId, Actor actor);

    DoctorName doctorName(UUID doctorId, Actor actor);
}
