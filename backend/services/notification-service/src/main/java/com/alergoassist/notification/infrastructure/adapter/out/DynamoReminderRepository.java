package com.alergoassist.notification.infrastructure.adapter.out;

import com.alergoassist.notification.infrastructure.config.ReminderItem;
import java.util.Map;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

@Repository
public class DynamoReminderRepository {
    private final DynamoDbTable<ReminderItem> table;

    public DynamoReminderRepository(DynamoDbTable<ReminderItem> table) { this.table = table; }

    public boolean apply(ReminderItem item) {
        try {
            table.putItem(PutItemEnhancedRequest.builder(ReminderItem.class).item(item)
                    .conditionExpression(Expression.builder()
                            .expression("attribute_not_exists(pk) OR appointmentVersion < :version OR (appointmentVersion = :version AND actionRank < :actionRank) OR (appointmentVersion = :version AND actionRank = :actionRank AND eventId < :eventId)")
                            .expressionValues(Map.of(":version", AttributeValue.fromN(Long.toString(item.getAppointmentVersion())),
                                    ":actionRank", AttributeValue.fromN(Integer.toString(item.getActionRank())),
                                    ":eventId", AttributeValue.fromS(item.getEventId())))
                            .build()).build());
            return true;
        } catch (ConditionalCheckFailedException duplicateOrOlder) {
            return false;
        }
    }

    public ReminderItem find(String appointmentId, String slot, String channel) {
        return table.getItem(GetItemEnhancedRequest.builder().key(Key.builder().partitionValue("REMINDER#" + appointmentId + "#" + slot + "#" + channel)
                .sortValue("STATE").build()).consistentRead(true).build());
    }

    public java.util.List<ReminderItem> due(java.time.Instant until, int limit) {
        String end = com.alergoassist.notification.infrastructure.config.NotificationItem.historySortKey(until, java.util.UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"));
        var pages = table.index("ReminderDueIndex").query(QueryEnhancedRequest.builder()
                .queryConditional(software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional.sortLessThanOrEqualTo(
                        Key.builder().partitionValue("REMINDER_DUE").sortValue(end).build())).scanIndexForward(true).limit(Math.min(limit, 100)).build());
        var iterator = pages.iterator();
        return iterator.hasNext() ? iterator.next().items() : java.util.List.of();
    }

    public boolean retireDue(ReminderItem item) {
        String dueKey = item.getDueSk(); item.setDuePk(null); item.setDueSk(null); item.setDueAt(null);
        try {
            table.updateItem(software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest.builder(ReminderItem.class).item(item)
                    .conditionExpression(Expression.builder().expression("duePk = :pk AND dueSk = :sk AND #action = :action AND appointmentVersion = :version")
                            .expressionNames(Map.of("#action", "action"))
                            .expressionValues(Map.of(":pk", AttributeValue.fromS("REMINDER_DUE"), ":sk", AttributeValue.fromS(dueKey),
                                    ":action", AttributeValue.fromS("UPSERT"), ":version", AttributeValue.fromN(Long.toString(item.getAppointmentVersion())))).build()).build());
            return true;
        } catch (ConditionalCheckFailedException changed) { return false; }
    }
}
