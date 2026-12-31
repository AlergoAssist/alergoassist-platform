package com.alergoassist.notification.application;

import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class NotificationApplicationService {
    private final NotificationRepository repository;
    private final Clock clock;
    private final OperationalStaffClient staff;

    public NotificationApplicationService(NotificationRepository repository, Clock clock) {
        this(repository, clock, null);
    }

    @Autowired
    public NotificationApplicationService(NotificationRepository repository, Clock clock, OperationalStaffClient staff) {
        this.repository = repository;
        this.clock = clock;
        this.staff = staff;
    }

    public NotificationRepository.SaveResult receive(String idempotencyKey, UUID recipientId, String type,
                                                     NotificationChannel channel, String title, String body) {
        return receive(idempotencyKey, recipientId, type, channel, title, body, null);
    }

    public NotificationRepository.SaveResult receive(String idempotencyKey, UUID recipientId, String type,
                                                     NotificationChannel channel, String title, String body,
                                                     UUID patientId) {
        UUID id = UUID.nameUUIDFromBytes((idempotencyKey + "\u0000" + recipientId + "\u0000" + channel).getBytes(StandardCharsets.UTF_8));
        var result = repository.saveIfAbsent(new Notification(id, recipientId, type, channel, title, body,
                Instant.now(clock), null, idempotencyKey, patientId));
        return result;
    }

    public NotificationRepository.SaveResult receiveWithOperationalFanout(String idempotencyKey, UUID doctorId,
                                                                            String type, String title, String body) {
        return receiveWithOperationalFanout(idempotencyKey, doctorId, type, title, body, null);
    }

    public NotificationRepository.SaveResult receiveWithOperationalFanout(String idempotencyKey, UUID doctorId,
                                                                            String type, String title, String body,
                                                                            UUID patientId) {
        var result = receive(idempotencyKey, doctorId, type, NotificationChannel.IN_APP, title, body, patientId);
        if ("PatientAssigned".equals(type)) {
            fanoutStaff(idempotencyKey, doctorId, type, NotificationChannel.IN_APP, title, body);
        }
        return result;
    }

    public void fanoutOperationalStaff(String idempotencyKey, UUID doctorId, String type, String title, String body) {
        receive(idempotencyKey, doctorId, type, NotificationChannel.IN_APP, title, body);
        fanoutStaff(idempotencyKey, doctorId, type, NotificationChannel.IN_APP, title, body);
    }

    private void fanoutStaff(String idempotencyKey, UUID excludedRecipient, String type,
                             NotificationChannel channel, String title, String body) {
        if (staff == null) return;
        for (UUID recipient : staff.activeRecipients()) {
            if (!recipient.equals(excludedRecipient)) {
                receive(idempotencyKey + "|staff", recipient, type, channel, title, body);
            }
        }
    }

    public Notification get(UUID recipientId, UUID id) {
        return repository.find(recipientId, id).orElseThrow(() -> new NotificationNotFound());
    }

    public NotificationRepository.NotificationPage history(UUID recipientId, int size, String cursor) {
        return repository.findHistory(recipientId, normalizeSize(size), cursor);
    }

    public long unreadCount(UUID recipientId) {
        return repository.countUnread(recipientId);
    }

    public Notification markRead(UUID recipientId, UUID id) {
        if (!repository.markRead(recipientId, id)) {
            throw new NotificationNotFound();
        }
        return get(recipientId, id);
    }

    public int markAllRead(UUID recipientId) {
        return repository.markAllRead(recipientId);
    }

    private int normalizeSize(int size) {
        return Math.max(1, Math.min(size, 100));
    }

    public static final class NotificationNotFound extends RuntimeException {}
    public static final class InvalidCursor extends RuntimeException {}
}
