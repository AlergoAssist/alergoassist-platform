package com.alergoassist.notification.infrastructure.config;

import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@DynamoDbBean
public class ReminderItem {
    private String pk;
    private String sk;
    private String duePk;
    private String dueSk;
    private String appointmentId;
    private String patientId;
    private String doctorId;
    private String recipientId;
    private String channel;
    private String slot;
    private String action;
    private int actionRank;
    private long appointmentVersion;
    private String eventId;
    private Instant startAt;
    private Instant dueAt;

    @DynamoDbPartitionKey public String getPk() { return pk; }
    public void setPk(String value) { pk = value; }
    @DynamoDbSortKey public String getSk() { return sk; }
    public void setSk(String value) { sk = value; }
    @DynamoDbSecondaryPartitionKey(indexNames = "ReminderDueIndex") public String getDuePk() { return duePk; }
    public void setDuePk(String value) { duePk = value; }
    @DynamoDbSecondarySortKey(indexNames = "ReminderDueIndex") public String getDueSk() { return dueSk; }
    public void setDueSk(String value) { dueSk = value; }
    public String getAppointmentId() { return appointmentId; }
    public void setAppointmentId(String value) { appointmentId = value; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String value) { patientId = value; }
    public String getDoctorId() { return doctorId; }
    public void setDoctorId(String value) { doctorId = value; }
    public String getRecipientId() { return recipientId; }
    public void setRecipientId(String value) { recipientId = value; }
    public String getChannel() { return channel; }
    public void setChannel(String value) { channel = value; }
    public String getSlot() { return slot; }
    public void setSlot(String value) { slot = value; }
    public String getAction() { return action; }
    public void setAction(String value) { action = value; }
    public int getActionRank() { return actionRank; }
    public void setActionRank(int value) { actionRank = value; }
    public long getAppointmentVersion() { return appointmentVersion; }
    public void setAppointmentVersion(long value) { appointmentVersion = value; }
    public String getEventId() { return eventId; }
    public void setEventId(String value) { eventId = value; }
    public Instant getStartAt() { return startAt; }
    public void setStartAt(Instant value) { startAt = value; }
    public Instant getDueAt() { return dueAt; }
    public void setDueAt(Instant value) { dueAt = value; }

    public static ReminderItem of(UUID appointmentId, UUID patientId, UUID doctorId, UUID recipientId,
                                  String channel, String slot, String action, long version, UUID eventId,
                                  Instant startAt) {
        var item = new ReminderItem();
        item.pk = "REMINDER#" + appointmentId + "#" + slot + "#" + channel;
        item.sk = "STATE";
        item.duePk = "REMINDER_DUE";
        item.dueAt = startAt.minus(java.time.Duration.ofHours("24H".equals(slot) ? 24 : 1));
        var dueTie = UUID.nameUUIDFromBytes((appointmentId + "\0" + slot + "\0" + channel)
                .getBytes(StandardCharsets.UTF_8));
        item.dueSk = NotificationItem.historySortKey(item.dueAt, dueTie);
        if ("CANCEL".equals(action)) {
            item.duePk = null;
            item.dueSk = null;
            item.dueAt = null;
        }
        item.appointmentId = appointmentId.toString(); item.patientId = patientId.toString();
        item.doctorId = doctorId.toString(); item.recipientId = recipientId == null ? null : recipientId.toString();
        item.channel = channel; item.slot = slot; item.action = action; item.appointmentVersion = version;
        item.actionRank = "CANCEL".equals(action) ? 1 : 0;
        item.eventId = eventId.toString(); item.startAt = startAt;
        return item;
    }
}
