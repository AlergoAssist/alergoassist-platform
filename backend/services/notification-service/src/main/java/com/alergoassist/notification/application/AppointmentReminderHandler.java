package com.alergoassist.notification.application;

import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import com.alergoassist.notification.infrastructure.config.ReminderItem;
import com.alergoassist.notification.domain.NotificationChannel;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;

@Service
public class AppointmentReminderHandler {
    private final DynamoReminderRepository reminders;
    private final DynamoDeliveryRepository deliveries;
    private final DeliveryApplicationService delivery;
    private final NotificationApplicationService notifications;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public AppointmentReminderHandler(DynamoReminderRepository reminders, DynamoDeliveryRepository deliveries,
                                      DeliveryApplicationService delivery, NotificationApplicationService notifications,
                                      ObjectMapper json, Clock clock) {
        this.reminders = reminders; this.deliveries = deliveries; this.delivery = delivery;
        this.notifications = notifications;
        this.json = json; this.clock = clock;
    }

    public AppointmentReminderHandler(DynamoReminderRepository reminders, ObjectMapper json) {
        this(reminders, null, null, null, json, Clock.systemUTC());
    }

    public AppointmentReminderHandler(DynamoReminderRepository reminders, DynamoDeliveryRepository deliveries,
                                      DeliveryApplicationService delivery, ObjectMapper json) {
        this(reminders, deliveries, delivery, null, json, Clock.systemUTC());
    }

    public void handle(String raw) {
        var command = parse(raw);
        for (String slot : new String[]{"24H", "1H"}) {
            reminders.apply(ReminderItem.of(command.appointmentId(), command.patientId(), command.doctorId(), command.doctorId(),
                    "IN_APP", slot, command.action(), command.version(), command.eventId(), command.startAt()));
            reminders.apply(ReminderItem.of(command.appointmentId(), command.patientId(), command.doctorId(), null,
                    "EMAIL", slot, command.action(), command.version(), command.eventId(), command.startAt()));
        }
        var currentEmailReminder = reminders.find(command.appointmentId().toString(), "1H", "EMAIL");
        var currentVersion = currentEmailReminder != null && currentEmailReminder.getAppointmentVersion() == command.version();
        var date = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy 'a las' HH:mm", java.util.Locale.forLanguageTag("es-EC"))
                .withZone(ZoneId.of("America/Guayaquil")).format(command.startAt());
        var appointmentNotice = ("AppointmentCreated".equals(command.eventType()) || "AppointmentRescheduled".equals(command.eventType()))
                && "UPSERT".equals(command.action()) && command.startAt().isAfter(clock.instant()) && currentVersion
                && "UPSERT".equals(currentEmailReminder.getAction()) && command.doctorDisplayName() != null;
        var cancellationNotice = "AppointmentCancelled".equals(command.eventType()) && command.cancellationNotice()
                && "CANCEL".equals(command.action()) && currentVersion && "CANCEL".equals(currentEmailReminder.getAction());
        if (("AppointmentCreated".equals(command.eventType()) || "AppointmentRescheduled".equals(command.eventType()))
                && "UPSERT".equals(command.action()) && command.startAt().isAfter(clock.instant()) && currentVersion
                && "UPSERT".equals(currentEmailReminder.getAction())
                && command.doctorDisplayName() != null && deliveries != null && delivery != null) {
            var confirmation = "AppointmentCreated".equals(command.eventType());
            var id = UUID.nameUUIDFromBytes(((confirmation ? "appointment-confirmation|" : "appointment-reschedule|")
                    + command.appointmentId() + (confirmation ? "" : "|" + command.version())).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var subject = confirmation ? "AlergoAssist | Confirmación de cita" : "AlergoAssist | Cita reprogramada";
            var pending = DeliveryItem.pending(id, command.patientId(), command.appointmentId(), confirmation ? "CONFIRMATION" : "RESCHEDULED",
                    subject, (confirmation ? "Tu cita" : "Tu cita reprogramada") + " con el Dr. " + command.doctorDisplayName()
                            + " está programada para " + date + ". Por favor, llega 30 minutos antes.\n\nAtentamente,\nEquipo AlergoAssist");
            if (deliveries.saveIfAbsent(pending)) delivery.retry(id);
        }
        if ((appointmentNotice || cancellationNotice) && notifications != null && deliveries != null && delivery != null) {
            var title = cancellationNotice ? "Cita cancelada" : ("AppointmentCreated".equals(command.eventType()) ? "Cita agendada" : "Cita reprogramada");
            var body = cancellationNotice ? "Tu cita programada para el " + date + " ha sido cancelada. No necesitas asistir."
                    : ("AppointmentCreated".equals(command.eventType()) ? "Tu cita está programada para " : "Tu cita fue reprogramada para ")
                    + date + ". Por favor, llega 30 minutos antes.";
            notifications.fanoutOperationalStaff("appointment-notice|" + command.eventType() + "|" + command.appointmentId()
                    + "|" + command.version(), command.doctorId(), command.eventType(), title, body);
        }
        if ("AppointmentCancelled".equals(command.eventType()) && command.cancellationNotice()
                && "CANCEL".equals(command.action()) && currentVersion
                && "CANCEL".equals(currentEmailReminder.getAction()) && deliveries != null && delivery != null) {
            var id = UUID.nameUUIDFromBytes(("appointment-cancellation|" + command.appointmentId() + "|" + command.version())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var pending = DeliveryItem.pending(id, command.patientId(), command.appointmentId(), "CANCELLED",
                    "AlergoAssist | Cita cancelada", "Tu cita programada para el " + date
                            + " ha sido cancelada. No necesitas asistir.\n\nAtentamente,\nEquipo AlergoAssist");
            if (deliveries.saveIfAbsent(pending)) delivery.retry(id);
        }
    }

    private ReminderCommand parse(String raw) {
        try {
            var envelope = json.readTree(raw);
            String eventType = required(envelope, "eventType");
            if (!Set.of("AppointmentCreated", "AppointmentRescheduled", "AppointmentCancelled", "AppointmentStatusChanged",
                    "AppointmentReminderRequested").contains(eventType)) throw new IllegalArgumentException();
            var eventVersion = envelope.path("eventVersion");
            if (!eventVersion.isNumber() || eventVersion.intValue() != 1) throw new IllegalArgumentException();
            UUID eventId = UUID.fromString(required(envelope, "eventId"));
            UUID appointmentId = UUID.fromString(required(envelope, "aggregateId"));
            long version;
            String action;
            JsonNode payload = envelope.path("payload");
            if ("AppointmentReminderRequested".equals(eventType)) {
                if (!payload.path("appointmentVersion").isNumber()) throw new IllegalArgumentException();
                version = payload.path("appointmentVersion").longValue();
                action = required(payload, "action");
                if (!Set.of("UPSERT", "CANCEL").contains(action)) throw new IllegalArgumentException();
            } else {
                if (!payload.path("version").isNumber()) throw new IllegalArgumentException();
                version = payload.path("version").longValue();
                String status = required(payload, "status");
                if (!Set.of("SCHEDULED", "CONFIRMED", "WAITING", "IN_CONSULTATION", "COMPLETED", "CANCELLED", "NO_SHOW")
                        .contains(status)) throw new IllegalArgumentException();
                action = Set.of("CANCELLED", "COMPLETED", "NO_SHOW", "WAITING", "IN_CONSULTATION").contains(status)
                        || "AppointmentCancelled".equals(eventType)
                        ? "CANCEL" : "UPSERT";
            }
            if (version < 0) throw new IllegalArgumentException();
            UUID patientId = UUID.fromString(required(payload, "patientId"));
            UUID doctorId = UUID.fromString(required(payload, "doctorId"));
            Instant startAt = Instant.parse(required(payload, "startAt"));
            String doctorDisplayName = payload.path("doctorDisplayName").isTextual() ? payload.path("doctorDisplayName").asString() : null;
            boolean cancellationNotice = payload.path("cancellationNotice").asBoolean(false);
            return new ReminderCommand(appointmentId, patientId, doctorId, action, version, eventId, startAt, eventType,
                    doctorDisplayName, cancellationNotice);
        } catch (RuntimeException invalid) {
            throw new InvalidAppointmentEnvelopeException(invalid);
        }
    }

    private static String required(JsonNode node, String name) {
        var value = node.path(name);
        if (value.isMissingNode() || value.isNull() || value.asString().isBlank()) throw new IllegalArgumentException();
        return value.asString();
    }

    public static class InvalidAppointmentEnvelopeException extends IllegalArgumentException {
        public InvalidAppointmentEnvelopeException(Throwable cause) {
            super("Invalid appointment messaging envelope.", cause);
        }
    }

    private record ReminderCommand(UUID appointmentId, UUID patientId, UUID doctorId, String action, long version,
                                   UUID eventId, Instant startAt, String eventType, String doctorDisplayName,
                                   boolean cancellationNotice) { }
}
