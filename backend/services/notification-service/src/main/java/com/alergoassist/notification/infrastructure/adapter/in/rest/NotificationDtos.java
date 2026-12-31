package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class NotificationDtos {
    record NotificationResponse(UUID id, UUID recipientId, String type, NotificationChannel channel, String title,
                                String body, Instant createdAt, Instant readAt, String status,
                                ReminderContext reminder, UUID patientId) {
        static NotificationResponse from(Notification n) {
            return new NotificationResponse(n.id(), n.recipientId(), n.type(), n.channel(), n.title(), n.body(),
                    n.createdAt(), n.readAt(), n.status().name(), reminderContext(n),
                    "PatientAssigned".equals(n.type()) && n.channel() == NotificationChannel.IN_APP ? n.patientId() : null);
        }

        private static ReminderContext reminderContext(Notification notification) {
            if (!"AppointmentReminder".equals(notification.type()) || notification.channel() != NotificationChannel.IN_APP) return null;
            var parts = notification.idempotencyKey().split("\\|", -1);
            if (parts.length != 4 || !"IN_APP".equals(parts[3]) || !("24H".equals(parts[2]) || "1H".equals(parts[2]))) return null;
            try {
                return new ReminderContext(UUID.fromString(parts[0]), Instant.parse(parts[1]), parts[2]);
            } catch (RuntimeException invalidKey) {
                return null;
            }
        }
    }
    record ReminderContext(UUID appointmentId, Instant scheduledAt, String slot) {}
    record PageResponse(List<NotificationResponse> items, String nextCursor) {}
    record CreateRequest(@NotBlank @Size(max = 300) String idempotencyKey, @NotNull UUID recipientId,
                         @NotBlank @Size(max = 80) String type, @NotNull NotificationChannel channel,
                         @NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 4000) String body,
                         UUID patientId) {
        CreateRequest(String idempotencyKey, UUID recipientId, String type, NotificationChannel channel,
                      String title, String body) {
            this(idempotencyKey, recipientId, type, channel, title, body, null);
        }

        CreateRequest {
            if (patientId != null && (!"PatientAssigned".equals(type) || channel != NotificationChannel.IN_APP)) {
                throw new IllegalArgumentException("patientId is only valid for PatientAssigned IN_APP notifications.");
            }
        }
    }
    record CountResponse(long unreadCount) {}
    record UpdatedCountResponse(int updated) {}
}
