package com.alergoassist.consultation;

import com.alergoassist.consultation.application.*;
import com.alergoassist.consultation.application.port.out.*;
import com.alergoassist.consultation.domain.Consultation;
import java.time.Clock; import java.time.Instant; import java.time.ZoneOffset; import java.util.*;
import org.junit.jupiter.api.Test; import org.springframework.transaction.*; import org.springframework.transaction.support.SimpleTransactionStatus;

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
}
