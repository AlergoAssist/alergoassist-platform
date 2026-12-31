package com.alergoassist.notification.application;

import com.alergoassist.notification.domain.Notification;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NotificationRepository {
    SaveResult saveIfAbsent(Notification notification);
    Optional<Notification> find(UUID recipientId, UUID id);
    NotificationPage findHistory(UUID recipientId, int size, String cursor);
    long countUnread(UUID recipientId);
    boolean markRead(UUID recipientId, UUID id);
    int markAllRead(UUID recipientId);

    record SaveResult(Notification notification, boolean created) {}
    record NotificationPage(List<Notification> items, String nextCursor) {}
}
