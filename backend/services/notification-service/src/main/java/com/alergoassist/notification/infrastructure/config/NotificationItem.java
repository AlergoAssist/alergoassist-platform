package com.alergoassist.notification.infrastructure.config;

import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@DynamoDbBean
public class NotificationItem {
    private String pk;
    private String sk;
    private String unreadPk;
    private String unreadSk;
    private String historyPk;
    private String historySk;
    private String id;
    private String recipientId;
    private String type;
    private String channel;
    private String title;
    private String body;
    private Instant createdAt;
    private Instant readAt;
    private String idempotencyKey;
    private String patientId;

    @DynamoDbPartitionKey public String getPk() { return pk; }
    public void setPk(String value) { pk = value; }
    @DynamoDbSortKey public String getSk() { return sk; }
    public void setSk(String value) { sk = value; }
    @DynamoDbSecondaryPartitionKey(indexNames = "UnreadIndex") public String getUnreadPk() { return unreadPk; }
    public void setUnreadPk(String value) { unreadPk = value; }
    @DynamoDbSecondarySortKey(indexNames = "UnreadIndex") public String getUnreadSk() { return unreadSk; }
    public void setUnreadSk(String value) { unreadSk = value; }
    @DynamoDbSecondaryPartitionKey(indexNames = "HistoryIndex") public String getHistoryPk() { return historyPk; }
    public void setHistoryPk(String value) { historyPk = value; }
    @DynamoDbSecondarySortKey(indexNames = "HistoryIndex") public String getHistorySk() { return historySk; }
    public void setHistorySk(String value) { historySk = value; }
    public String getId() { return id; }
    public void setId(String value) { id = value; }
    public String getRecipientId() { return recipientId; }
    public void setRecipientId(String value) { recipientId = value; }
    public String getType() { return type; }
    public void setType(String value) { type = value; }
    public String getChannel() { return channel; }
    public void setChannel(String value) { channel = value; }
    public String getTitle() { return title; }
    public void setTitle(String value) { title = value; }
    public String getBody() { return body; }
    public void setBody(String value) { body = value; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant value) { createdAt = value; }
    public Instant getReadAt() { return readAt; }
    public void setReadAt(Instant value) { readAt = value; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String value) { idempotencyKey = value; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String value) { patientId = value; }

    public static NotificationItem from(Notification notification) {
        var item = new NotificationItem();
        item.pk = "USER#" + notification.recipientId();
        item.sk = "NOTIFICATION#" + notification.id();
        item.unreadPk = notification.readAt() == null ? item.pk : null;
        item.unreadSk = notification.readAt() == null ? historySortKey(notification.createdAt(), notification.id()) : null;
        item.historyPk = item.pk;
        item.historySk = historySortKey(notification.createdAt(), notification.id());
        item.id = notification.id().toString();
        item.recipientId = notification.recipientId().toString();
        item.type = notification.type();
        item.channel = notification.channel().name();
        item.title = notification.title();
        item.body = notification.body();
        item.createdAt = notification.createdAt();
        item.readAt = notification.readAt();
        item.idempotencyKey = notification.idempotencyKey();
        item.patientId = notification.patientId() == null ? null : notification.patientId().toString();
        return item;
    }

    public Notification toDomain() {
        return new Notification(UUID.fromString(id), UUID.fromString(recipientId), type,
                NotificationChannel.valueOf(channel), title, body, createdAt, readAt, idempotencyKey,
                patientId == null || patientId.isBlank() ? null : UUID.fromString(patientId));
    }

    public static String historySortKey(Instant createdAt, UUID id) {
        return String.format(Locale.ROOT, "%020d%09d#%s", createdAt.getEpochSecond(), createdAt.getNano(), id);
    }
}
