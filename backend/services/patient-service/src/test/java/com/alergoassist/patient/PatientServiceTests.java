package com.alergoassist.patient;

import com.alergoassist.patient.application.PatientFailure;
import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.application.RequestActor;
import com.alergoassist.patient.application.port.out.AssignmentRepository;
import com.alergoassist.patient.application.port.out.AuditPort;
import com.alergoassist.patient.application.port.out.PatientRepository;
import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import com.alergoassist.patient.domain.model.PatientStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PatientServiceTests {

    private final Instant now = Instant.parse("2026-07-21T05:00:00Z");
    private final UUID user = UUID.randomUUID();
    private final PatientRepository patients = mock(PatientRepository.class);
    private final AssignmentRepository assignments = mock(AssignmentRepository.class);
    private final AuditPort audit = mock(AuditPort.class);
    private final PatientService service = new PatientService(patients, assignments, audit, Clock.fixed(now, ZoneOffset.UTC));

    @Test
    void unchangedStatusIsReadOnlyAndStillRequiresTheCurrentVersion() {
        var patient = Patient.register(new PatientDetails(DocumentType.OTHER, "TEST-001", "Synthetic", "Patient",
                LocalDate.of(1990, 1, 1), PatientSex.UNKNOWN, null, null, null, null, null, null, null), user, now);
        var actor = new RequestActor(user, Set.of("ASSISTANT"), Set.of("PATIENT_UPDATE"), UUID.randomUUID());
        when(patients.findForChange(patient.id())).thenReturn(Optional.of(patient));
        assertThat(service.changeStatus(patient.id(), PatientStatus.ACTIVE, "Synthetic reason", 0L, actor).patient())
                .isSameAs(patient);
        verify(patients).findForChange(patient.id());
        verify(assignments).currentDoctor(patient.id());
        verifyNoMoreInteractions(patients, assignments);
        verifyNoInteractions(audit);

        assertThatThrownBy(() -> service.changeStatus(patient.id(), PatientStatus.ACTIVE, "Synthetic reason", 1L, actor))
                .isInstanceOfSatisfying(PatientFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(PatientFailure.Kind.CONFLICT));
        verifyNoInteractions(audit);
    }

    @Test
    void administratorCannotWritePatientDataWithPermissionAlone() {
        var actor = new RequestActor(user, Set.of("ADMIN"), Set.of("PATIENT_UPDATE"), UUID.randomUUID());
        assertThatThrownBy(() -> service.changeStatus(UUID.randomUUID(), PatientStatus.INACTIVE, "Synthetic reason", 0L, actor))
                .isInstanceOfSatisfying(PatientFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(PatientFailure.Kind.FORBIDDEN));
        verifyNoInteractions(patients, assignments, audit);
    }
}
