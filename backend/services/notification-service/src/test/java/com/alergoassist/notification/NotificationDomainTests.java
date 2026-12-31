package com.alergoassist.notification;

import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationDomainTests {
    @Test
    void startsUnreadAndTransitionsOnlyOnce() {
        var notification = new Notification(UUID.randomUUID(), UUID.randomUUID(), "PatientAssigned", NotificationChannel.IN_APP,
                "Synthetic title", "Synthetic body", Instant.parse("2026-12-29T20:00:00Z"), null, "event-1");
        var read = notification.markRead(Instant.parse("2026-12-29T20:01:00Z"));
        assertThat(notification.status().name()).isEqualTo("UNREAD");
        assertThat(read.status().name()).isEqualTo("READ");
        assertThat(read.markRead(Instant.parse("2026-12-29T20:02:00Z")).readAt()).isEqualTo(read.readAt());
    }

    @Test
    void rejectsUnboundedNotificationContent() {
        assertThatThrownBy(() -> new Notification(UUID.randomUUID(), UUID.randomUUID(), "x", NotificationChannel.EMAIL,
                "x".repeat(201), "body", Instant.now(), null, "key"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
