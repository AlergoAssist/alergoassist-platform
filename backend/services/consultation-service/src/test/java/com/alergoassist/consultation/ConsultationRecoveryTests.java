package com.alergoassist.consultation;

import com.alergoassist.consultation.application.*;
import com.alergoassist.consultation.application.port.out.*;
import com.alergoassist.consultation.domain.Consultation;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.*;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConsultationRecoveryTests {
    private static PlatformTransactionManager transactions() {
        return new PlatformTransactionManager() {
            public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            public void commit(TransactionStatus status) {}
            public void rollback(TransactionStatus status) {}
        };
    }

    @Test
    void resumesCreateAfterAppointmentTransitionWasAlreadyApplied() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID appointment = UUID.randomUUID(); UUID doctor = UUID.randomUUID(); UUID patient = UUID.randomUUID(); UUID actorId = UUID.randomUUID();
        var remote = new AppointmentGateway.Appointment(appointment, patient, doctor, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, "IN_CONSULTATION", 4);
        var draft = new Consultation(UUID.randomUUID(), appointment, patient, doctor, Consultation.Status.DRAFT, null, null, null, null, null, null, Instant.EPOCH, null, Instant.EPOCH, Instant.EPOCH, 0);
        when(consultations.findByAppointment(appointment)).thenReturn(Optional.empty());
        when(operations.ensureCreate(eq(appointment), any())).thenReturn(new ConsultationOperationStore.Operation(UUID.randomUUID(), "CREATE:" + appointment, "CREATE", appointment, null, "IN_CONSULTATION", "PENDING", 1, Instant.EPOCH, "POSTGRES_FAILED"));
        when(appointments.get(eq(appointment), any())).thenReturn(remote);
        when(consultations.insert(any())).thenReturn(draft);
        var service = new ConsultationService(consultations, outbox, appointments, operations, audit, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), transactions());

        var result = service.createDraft(appointment, new Consultation.Fields(null, null, null, null, null, null), new Actor(doctor, Set.of("DOCTOR"), "token", actorId));

        assertThat(result).isEqualTo(draft);
        verify(consultations).insert(any());
        verify(operations).succeeded(startsWith("CREATE:"), eq(draft.id()), any());
        verify(appointments, never()).changeStatus(any(), any(), anyLong(), any());
    }

    @Test
    void resumesCompleteAfterAppointmentTransitionWasAlreadyApplied() {
        var appointments = mock(AppointmentGateway.class); var consultations = mock(ConsultationStore.class);
        var outbox = mock(OutboxStore.class); var operations = mock(ConsultationOperationStore.class); var audit = mock(AuditStore.class);
        UUID consultationId = UUID.randomUUID(); UUID appointment = UUID.randomUUID(); UUID doctor = UUID.randomUUID(); UUID patient = UUID.randomUUID(); UUID actorId = UUID.randomUUID();
        var draft = new Consultation(consultationId, appointment, patient, doctor, Consultation.Status.DRAFT, null, null, null, null, null, null, Instant.EPOCH, null, Instant.EPOCH, Instant.EPOCH, 2);
        var completed = new Consultation(consultationId, appointment, patient, doctor, Consultation.Status.COMPLETED, null, null, null, null, null, null, Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, 3);
        var remote = new AppointmentGateway.Appointment(appointment, patient, doctor, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, "COMPLETED", 7);
        var operation = new ConsultationOperationStore.Operation(UUID.randomUUID(), "COMPLETE:" + consultationId, "COMPLETE", appointment, consultationId, "COMPLETED", "PENDING", 1, Instant.EPOCH, "LOCAL_WRITE_FAILED");
        when(consultations.find(consultationId)).thenReturn(Optional.of(draft));
        when(operations.ensureComplete(eq(consultationId), eq(appointment), any())).thenReturn(operation);
        when(appointments.get(eq(appointment), any())).thenReturn(remote);
        when(consultations.update(any(), eq(2L))).thenReturn(completed);
        var service = new ConsultationService(consultations, outbox, appointments, operations, audit, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), transactions());

        var result = service.complete(consultationId, 2, new Consultation.Fields(null, null, null, null, null, null), new Actor(doctor, Set.of("DOCTOR"), "token", actorId));

        assertThat(result).isEqualTo(completed);
        verify(appointments, never()).changeStatus(any(), any(), anyLong(), any());
        verify(operations).succeeded(eq(operation.key()), eq(consultationId), any());
    }
}
