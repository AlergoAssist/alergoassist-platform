package com.alergoassist.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alergoassist.notification.application.AppointmentReminderHandler;
import com.alergoassist.notification.infrastructure.adapter.in.messaging.AppointmentMessagingListeners;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import com.alergoassist.notification.application.DeliveryApplicationService;
import com.alergoassist.notification.infrastructure.config.ReminderItem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

class AppointmentMessagingTests {
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID APPOINTMENT = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID DOCTOR = UUID.randomUUID();

    @Test
    void kafkaAppointmentAndRabbitReminderUseTheSameVersionedState() {
        var repository = Mockito.mock(DynamoReminderRepository.class);
        var handler = new AppointmentReminderHandler(repository, new ObjectMapper());
        var listeners = new AppointmentMessagingListeners(handler);
        listeners.appointmentEvent(envelope("AppointmentCreated", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"version\":2,\"status\":\"SCHEDULED\"}"));
        listeners.reminderRequest(envelope("AppointmentReminderRequested", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"appointmentVersion\":2,\"action\":\"UPSERT\"}"));

        var captor = ArgumentCaptor.forClass(ReminderItem.class);
        verify(repository, times(8)).apply(captor.capture());
        assertThat(captor.getAllValues()).allMatch(item -> item.getAppointmentId().equals(APPOINTMENT.toString()));
        assertThat(captor.getAllValues()).filteredOn(item -> "IN_APP".equals(item.getChannel()))
                .allMatch(item -> DOCTOR.toString().equals(item.getRecipientId()));
        assertThat(captor.getAllValues()).filteredOn(item -> "EMAIL".equals(item.getChannel()))
                .allMatch(item -> item.getRecipientId() == null && PATIENT.toString().equals(item.getPatientId()));
    }

    @Test
    void cancellationProducesOnlyDurableCancelledStates() {
        var repository = Mockito.mock(DynamoReminderRepository.class);
        var handler = new AppointmentReminderHandler(repository, new ObjectMapper());
        handler.handle(envelope("AppointmentCancelled", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"version\":3,\"status\":\"CANCELLED\"}"));
        var captor = ArgumentCaptor.forClass(ReminderItem.class);
        verify(repository, times(4)).apply(captor.capture());
        assertThat(captor.getAllValues()).allMatch(item -> "CANCEL".equals(item.getAction()) && item.getDuePk() == null);
    }

    @Test
    void terminalStatusCancelsAndUnsupportedEnvelopeIsRejected() {
        var repository = Mockito.mock(DynamoReminderRepository.class);
        var handler = new AppointmentReminderHandler(repository, new ObjectMapper());
        handler.handle(envelope("AppointmentStatusChanged", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"version\":4,\"status\":\"COMPLETED\"}"));
        var captor = ArgumentCaptor.forClass(ReminderItem.class);
        verify(repository, times(4)).apply(captor.capture());
        assertThat(captor.getAllValues()).allMatch(item -> "CANCEL".equals(item.getAction()));

        assertThatThrownBy(() -> handler.handle(envelope("AppointmentUnknown", "{}")))
                .isInstanceOf(AppointmentReminderHandler.InvalidAppointmentEnvelopeException.class);
        assertThatThrownBy(() -> handler.handle(envelopeWithVersion(2, "AppointmentCreated", "{}")))
                .isInstanceOf(AppointmentReminderHandler.InvalidAppointmentEnvelopeException.class);
    }

    @Test
    void createdAppointmentWithDoctorNameCreatesOneConfirmationDelivery() {
        var reminders = Mockito.mock(DynamoReminderRepository.class);
        var deliveries = Mockito.mock(DynamoDeliveryRepository.class);
        var delivery = Mockito.mock(DeliveryApplicationService.class);
        when(deliveries.saveIfAbsent(any())).thenReturn(true);
        when(reminders.find(APPOINTMENT.toString(), "1H", "EMAIL"))
                .thenReturn(ReminderItem.of(APPOINTMENT, PATIENT, DOCTOR, null, "EMAIL", "1H", "UPSERT", 0,
                        EVENT, Instant.parse("2027-01-01T12:00:00Z")));
        var handler = new AppointmentReminderHandler(reminders, deliveries, delivery, new ObjectMapper());
        handler.handle(envelope("AppointmentCreated", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"version\":0,\"status\":\"SCHEDULED\",\"doctorDisplayName\":\"Ana Ruiz\"}"));
        verify(deliveries, times(1)).saveIfAbsent(any());
        verify(delivery, times(1)).retry(any());
        verify(reminders, times(4)).apply(any());
    }

    private static String envelope(String eventType, String payload) {
        return envelopeWithVersion(1, eventType, payload);
    }

    private static String envelopeWithVersion(int version, String eventType, String payload) {
        return "{\"eventId\":\"" + EVENT + "\",\"eventType\":\"" + eventType
                + "\",\"eventVersion\":" + version + ",\"aggregateId\":\"" + APPOINTMENT
                + "\",\"occurredAt\":\"2026-12-30T00:00:00Z\",\"correlationId\":\"" + UUID.randomUUID()
                + "\",\"payload\":" + payload + "}";
    }
}
