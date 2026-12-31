package com.alergoassist.notification.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record Notification(UUID id, UUID recipientId, String type, NotificationChannel channel,
                           String title, String body, Instant createdAt, Instant readAt,
                           String idempotencyKey, UUID patientId) {
    public Notification(UUID id, UUID recipientId, String type, NotificationChannel channel,
                        String title, String body, Instant createdAt, Instant readAt,
                        String idempotencyKey) {
        this(id, recipientId, type, channel, title, body, createdAt, readAt, idempotencyKey, null);
    }
    public Notification {
        Objects.requireNonNull(id);
        Objects.requireNonNull(recipientId);
        requireText(type, "type");
        Objects.requireNonNull(channel);
        requireText(title, "title");
        requireText(body, "body");
        Objects.requireNonNull(createdAt);
        requireText(idempotencyKey, "idempotencyKey");
        if (title.length() > 200 || body.length() > 4000 || type.length() > 80 || idempotencyKey.length() > 300) {
            throw new IllegalArgumentException("Notification field exceeds its maximum length.");
        }
    }

    public Notification markRead(Instant at) {
        return readAt == null ? new Notification(id, recipientId, type, channel, title, body, createdAt, at, idempotencyKey, patientId) : this;
    }

    public NotificationStatus status() {
        return readAt == null ? NotificationStatus.UNREAD : NotificationStatus.READ;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank.");
        }
    }
}
