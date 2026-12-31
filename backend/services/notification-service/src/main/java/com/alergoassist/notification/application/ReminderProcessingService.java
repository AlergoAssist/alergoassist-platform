package com.alergoassist.notification.application;

import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import com.alergoassist.notification.infrastructure.config.ReminderItem;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class ReminderProcessingService {
    private final DynamoReminderRepository reminders; private final DynamoDeliveryRepository deliveries;
    private final NotificationApplicationService notifications; private final DeliveryApplicationService delivery;
    private final Clock clock;
    public ReminderProcessingService(DynamoReminderRepository reminders, DynamoDeliveryRepository deliveries,
            NotificationApplicationService notifications, DeliveryApplicationService delivery, Clock clock) {
        this.reminders = reminders; this.deliveries = deliveries; this.notifications = notifications; this.delivery = delivery; this.clock = clock;
    }
    public int process(int limit) {
        int processed = 0; Instant now = clock.instant();
        for (ReminderItem item : reminders.due(now, limit)) {
            if (!"UPSERT".equals(item.getAction()) || item.getDueAt() == null || item.getStartAt().isBefore(now)) continue;
            var current = reminders.find(item.getAppointmentId(), item.getSlot(), item.getChannel());
            if (current == null || current.getAppointmentVersion() != item.getAppointmentVersion()
                    || !"UPSERT".equals(current.getAction()) || current.getStartAt().isBefore(now)) {
                reminders.retireDue(item);
                continue;
            }
            if ("IN_APP".equals(item.getChannel())) {
                notifications.receive(item.getAppointmentId() + "|" + item.getStartAt() + "|" + item.getSlot() + "|IN_APP", UUID.fromString(item.getDoctorId()),
                        "AppointmentReminder", com.alergoassist.notification.domain.NotificationChannel.IN_APP,
                        "Appointment reminder", "Your appointment reminder is due.");
                if (reminders.retireDue(item)) processed++;
            } else if ("EMAIL".equals(item.getChannel())) {
                UUID id = UUID.nameUUIDFromBytes((item.getAppointmentId() + "|" + item.getStartAt() + "|" + item.getSlot() + "|EMAIL").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var date = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy 'a las' HH:mm", Locale.forLanguageTag("es-EC"))
                        .withZone(ZoneId.of("America/Guayaquil")).format(item.getStartAt());
                var pending = DeliveryItem.pending(id, UUID.fromString(item.getPatientId()), UUID.fromString(item.getAppointmentId()), item.getSlot(),
                        "AlergoAssist | Recordatorio de cita", "Tu recordatorio de cita está programado para " + date
                                + ". Por favor, llega 30 minutos antes.\n\nAtentamente,\nEquipo AlergoAssist");
                if (deliveries.saveIfAbsent(pending)) delivery.retry(id);
                if (reminders.retireDue(item)) processed++;
            }
        }
        return processed;
    }
}
