package com.alergoassist.consultation;

import com.alergoassist.consultation.application.*;
import com.alergoassist.consultation.application.port.out.*;
import com.alergoassist.consultation.domain.Consultation;
import com.alergoassist.consultation.domain.ConsultationFailure;
import java.time.Clock; import java.time.Instant; import java.time.ZoneOffset; import java.util.*;
import org.junit.jupiter.api.Test; import org.springframework.transaction.*; import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*; import static org.mockito.Mockito.*;

class ConsultationServiceTests {
    @Test
    void rejectsCreationWhenAppointmentIsCancelled() {
        var appointments=mock(AppointmentGateway.class); var consultations=mock(ConsultationStore.class); var outbox=mock(OutboxStore.class); var operations=mock(ConsultationOperationStore.class); var audit=mock(AuditStore.class);
        UUID doctor=UUID.randomUUID(); UUID appointment=UUID.randomUUID();
        when(consultations.findByAppointment(appointment)).thenReturn(Optional.empty());
        when(appointments.get(eq(appointment), any())).thenReturn(new AppointmentGateway.Appointment(appointment,UUID.randomUUID(),doctor,UUID.randomUUID(),Instant.now(),Instant.now(),"CANCELLED",0));
        PlatformTransactionManager transactions = new PlatformTransactionManager() { public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); } public void commit(TransactionStatus status) {} public void rollback(TransactionStatus status) {} };
        when(operations.ensureCreate(eq(appointment), any())).thenReturn(new ConsultationOperationStore.Operation(UUID.randomUUID(),"CREATE:"+appointment,"CREATE",appointment,null,"IN_CONSULTATION","PENDING",0,Instant.EPOCH,null));
        var service=new ConsultationService(consultations,outbox,appointments,operations,audit,Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),transactions);
        var actor=new Actor(doctor,Set.of("DOCTOR"),"token",UUID.randomUUID());
        assertThatThrownBy(() -> service.createDraft(appointment,new Consultation.Fields(null,null,null,null,null,null),actor)).isInstanceOf(RuntimeException.class);
        verify(appointments, never()).changeStatus(any(),any(),anyLong(),any());
    }

    @Test
    void responsibleDoctorCanCreateDraftAndAdvanceAppointment() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID appointment = UUID.randomUUID(); UUID doctor = UUID.randomUUID(); UUID patient = UUID.randomUUID();
        var remote = new AppointmentGateway.Appointment(appointment, patient, doctor, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, "WAITING", 3);
        var draft = new Consultation(UUID.randomUUID(), appointment, patient, doctor, Consultation.Status.DRAFT, null, null, null, null, null, null, Instant.EPOCH, null, Instant.EPOCH, Instant.EPOCH, 0);
        when(consultations.findByAppointment(appointment)).thenReturn(Optional.empty());
        when(appointments.get(eq(appointment), any())).thenReturn(remote);
        when(operations.ensureCreate(eq(appointment), any())).thenReturn(mock(ConsultationOperationStore.Operation.class));
        when(consultations.insert(any())).thenReturn(draft);
        var service = service(consultations, outbox, appointments, operations, audit);

        assertThat(service.createDraft(appointment, fields(), new Actor(doctor, Set.of("DOCTOR"), "token", UUID.randomUUID()))).isEqualTo(draft);
        verify(appointments).changeStatus(eq(appointment), eq("IN_CONSULTATION"), eq(3L), any());
        verify(audit).append(eq(draft.id()), eq(doctor), eq("CONSULTATION_CREATED"), any(), any());

        when(consultations.find(draft.id())).thenReturn(Optional.of(draft));
        when(consultations.update(any(), eq(0L))).thenReturn(draft);
        assertThat(service.updateDraft(draft.id(), 0, fields(), new Actor(doctor, Set.of("DOCTOR"), "token", UUID.randomUUID()))).isEqualTo(draft);
        verify(audit).append(eq(draft.id()), eq(doctor), eq("CONSULTATION_UPDATED"), any(), any());
    }

    @Test
    void adminCanReadButCannotModifyClinicalData() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID consultation = UUID.randomUUID(); UUID doctor = UUID.randomUUID();
        var value = new Consultation(consultation, UUID.randomUUID(), UUID.randomUUID(), doctor, Consultation.Status.DRAFT, null, null, null, null, null, null, Instant.EPOCH, null, Instant.EPOCH, Instant.EPOCH, 2);
        when(consultations.find(consultation)).thenReturn(Optional.of(value));
        var service = service(consultations, outbox, appointments, operations, audit);
        var admin = new Actor(UUID.randomUUID(), Set.of("ADMIN"), "token", UUID.randomUUID());

        assertThat(service.get(consultation, admin)).isEqualTo(value);
        assertThatThrownBy(() -> service.updateDraft(consultation, 2, fields(), admin))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.FORBIDDEN);
        assertThatThrownBy(() -> service.complete(consultation, 2, fields(), admin))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.FORBIDDEN);
        UUID appointment = UUID.randomUUID();
        when(consultations.findByAppointment(appointment)).thenReturn(Optional.empty());
        when(appointments.get(eq(appointment), any())).thenReturn(new AppointmentGateway.Appointment(
                appointment, UUID.randomUUID(), doctor, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, "WAITING", 1));
        assertThatThrownBy(() -> service.createDraft(appointment, fields(), admin))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.FORBIDDEN);
        verify(appointments).get(eq(appointment), any());
        verify(appointments, never()).changeStatus(any(), any(), anyLong(), any());
        verifyNoInteractions(outbox, operations, audit);
    }

    @Test
    void nonOwnerDoctorAssistantAndNurseAreDeniedWithoutClinicalSideEffects() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID consultation = UUID.randomUUID(); UUID appointment = UUID.randomUUID(); UUID doctor = UUID.randomUUID();
        var value = new Consultation(consultation, appointment, UUID.randomUUID(), doctor, Consultation.Status.DRAFT, null, null, null, null, null, null, Instant.EPOCH, null, Instant.EPOCH, Instant.EPOCH, 2);
        when(consultations.find(consultation)).thenReturn(Optional.of(value));
        when(consultations.findByAppointment(appointment)).thenReturn(Optional.of(value));
        var service = service(consultations, outbox, appointments, operations, audit);
        for (var actor : List.of(
                new Actor(UUID.randomUUID(), Set.of("DOCTOR"), "token", UUID.randomUUID()),
                new Actor(UUID.randomUUID(), Set.of("ASSISTANT"), "token", UUID.randomUUID()),
                new Actor(UUID.randomUUID(), Set.of("NURSE"), "token", UUID.randomUUID()))) {
            assertThatThrownBy(() -> service.get(consultation, actor)).isInstanceOf(ConsultationFailure.class);
            assertThatThrownBy(() -> service.updateDraft(consultation, 2, fields(), actor)).isInstanceOf(ConsultationFailure.class);
            assertThatThrownBy(() -> service.createDraft(appointment, fields(), actor)).isInstanceOf(ConsultationFailure.class);
        }
        verifyNoInteractions(appointments, outbox, operations, audit);
    }

    @Test
    void completedConsultationCannotBeUpdatedByItsResponsibleDoctor() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID consultation = UUID.randomUUID(); UUID doctor = UUID.randomUUID();
        var value = new Consultation(consultation, UUID.randomUUID(), UUID.randomUUID(), doctor, Consultation.Status.COMPLETED, null, null, null, null, null, null, Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, 2);
        when(consultations.find(consultation)).thenReturn(Optional.of(value));
        var service = service(consultations, outbox, appointments, operations, audit);
        assertThatThrownBy(() -> service.updateDraft(consultation, 2, fields(), new Actor(doctor, Set.of("DOCTOR"), "token", UUID.randomUUID())))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.CONFLICT);
        verifyNoInteractions(appointments, outbox, operations, audit);
    }

    private static Consultation.Fields fields() { return new Consultation.Fields("reason", "symptoms", null, null, null, null); }

    private static ConsultationService service(ConsultationStore consultations, OutboxStore outbox, AppointmentGateway appointments,
                                               ConsultationOperationStore operations, AuditStore audit) {
        var transactions = new PlatformTransactionManager() {
            public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            public void commit(TransactionStatus status) {}
            public void rollback(TransactionStatus status) {}
        };
        return new ConsultationService(consultations, outbox, appointments, operations, audit,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), transactions);
    }
}
