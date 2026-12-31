package com.alergoassist.notification.infrastructure.config;

import java.time.Instant;
import java.util.UUID;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@DynamoDbBean
public class DeliveryItem {
    private String pk, sk, patientId, appointmentId, slot, status, subject, body, lastError;
    private String deliveryPk, deliverySk;
    private int attempts;
    private Instant updatedAt;
    @DynamoDbPartitionKey public String getPk() { return pk; } public void setPk(String v) { pk = v; }
    @DynamoDbSortKey public String getSk() { return sk; } public void setSk(String v) { sk = v; }
    public String getPatientId() { return patientId; } public void setPatientId(String v) { patientId = v; }
    public String getAppointmentId() { return appointmentId; } public void setAppointmentId(String v) { appointmentId = v; }
    public String getSlot() { return slot; } public void setSlot(String v) { slot = v; }
    public String getStatus() { return status; } public void setStatus(String v) { status = v; }
    public String getSubject() { return subject; } public void setSubject(String v) { subject = v; }
    public String getBody() { return body; } public void setBody(String v) { body = v; }
    public String getLastError() { return lastError; } public void setLastError(String v) { lastError = v; }
    @software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey(indexNames = "DeliveryIndex") public String getDeliveryPk() { return deliveryPk; } public void setDeliveryPk(String v) { deliveryPk = v; }
    @software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey(indexNames = "DeliveryIndex") public String getDeliverySk() { return deliverySk; } public void setDeliverySk(String v) { deliverySk = v; }
    public int getAttempts() { return attempts; } public void setAttempts(int v) { attempts = v; }
    public Instant getUpdatedAt() { return updatedAt; } public void setUpdatedAt(Instant v) { updatedAt = v; }
    public static DeliveryItem pending(UUID id, UUID patient, UUID appointment, String slot, String subject, String body) {
        var item = new DeliveryItem(); item.pk = "DELIVERY#" + id; item.sk = "STATE"; item.patientId = patient.toString();
        item.appointmentId = appointment.toString(); item.slot = slot; item.status = "PENDING"; item.subject = subject; item.body = body;
        item.updatedAt = Instant.now(); item.deliveryPk = "DELIVERY_STATUS#PENDING"; item.deliverySk = item.updatedAt.toString() + "#" + id; return item;
    }
    public UUID id() { return UUID.fromString(pk.substring("DELIVERY#".length())); }
}
