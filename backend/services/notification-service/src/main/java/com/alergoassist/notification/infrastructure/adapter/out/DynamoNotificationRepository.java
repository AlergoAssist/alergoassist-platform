package com.alergoassist.notification.infrastructure.adapter.out;

import com.alergoassist.notification.application.NotificationRepository;
import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.infrastructure.config.NotificationItem;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.alergoassist.notification.application.NotificationApplicationService.InvalidCursor;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Select;

@Repository
public class DynamoNotificationRepository implements NotificationRepository {
    private static final String INDEX = "UnreadIndex";
    private final DynamoDbTable<NotificationItem> table;

    public DynamoNotificationRepository(DynamoDbTable<NotificationItem> table) { this.table = table; }

    @Override
    public SaveResult saveIfAbsent(Notification notification) {
        var item = NotificationItem.from(notification);
        try {
            table.putItem(PutItemEnhancedRequest.builder(NotificationItem.class).item(item)
                    .conditionExpression(Expression.builder().expression("attribute_not_exists(pk)").build()).build());
            return new SaveResult(notification, true);
        } catch (ConditionalCheckFailedException duplicate) {
            return new SaveResult(findByIdempotentId(notification).orElseThrow(), false);
        }
    }

    private Optional<Notification> findByIdempotentId(Notification notification) {
        return Optional.ofNullable(table.getItem(GetItemEnhancedRequest.builder().key(Key.builder()
                        .partitionValue("USER#" + notification.recipientId()).sortValue("NOTIFICATION#" + notification.id()).build())
                .consistentRead(true).build())).map(NotificationItem::toDomain);
    }

    @Override public Optional<Notification> find(UUID recipientId, UUID id) {
        return Optional.ofNullable(table.getItem(GetItemEnhancedRequest.builder().key(Key.builder()
                .partitionValue("USER#" + recipientId).sortValue("NOTIFICATION#" + id).build())
                .consistentRead(true).build())).map(NotificationItem::toDomain);
    }

    @Override public NotificationPage findHistory(UUID recipientId, int size, String cursor) {
        var request = QueryEnhancedRequest.builder().queryConditional(software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional
                .keyEqualTo(Key.builder().partitionValue("USER#" + recipientId).build())).scanIndexForward(false).limit(size);
        if (cursor != null && !cursor.isBlank()) {
            request.exclusiveStartKey(decodeCursor(cursor, recipientId));
        }
        Page<NotificationItem> page = table.index("HistoryIndex").query(request.build()).iterator().next();
        String next = page.lastEvaluatedKey() == null || page.lastEvaluatedKey().isEmpty() ? null : encodeCursor(page.lastEvaluatedKey());
        return new NotificationPage(page.items().stream().map(NotificationItem::toDomain).toList(), next);
    }

    @Override public long countUnread(UUID recipientId) {
        var pages = table.index(INDEX).query(QueryEnhancedRequest.builder()
                .queryConditional(software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional.keyEqualTo(Key.builder()
                        .partitionValue("USER#" + recipientId).build())).select(Select.COUNT).build());
        long count = 0;
        for (Page<NotificationItem> page : pages) count += page.count();
        return count;
    }

    @Override public boolean markRead(UUID recipientId, UUID id) {
        var current = find(recipientId, id);
        if (current.isEmpty()) return false;
        var item = NotificationItem.from(current.get().markRead(Instant.now()));
        try {
            table.updateItem(UpdateItemEnhancedRequest.builder(NotificationItem.class).item(item)
                    .conditionExpression(Expression.builder().expression("attribute_exists(pk) AND attribute_not_exists(readAt)").build()).build());
            return true;
        } catch (ConditionalCheckFailedException alreadyRead) { return true; }
    }

    @Override public int markAllRead(UUID recipientId) {
        var pages = table.index(INDEX).query(r -> r.queryConditional(software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional
                .keyEqualTo(Key.builder().partitionValue("USER#" + recipientId).build())));
        int changed = 0;
        for (var page : pages) {
            for (var item : page.items()) {
                var domain = item.toDomain();
                var updated = NotificationItem.from(domain.markRead(Instant.now()));
                try {
                    table.updateItem(UpdateItemEnhancedRequest.builder(NotificationItem.class).item(updated)
                            .conditionExpression(Expression.builder().expression("attribute_exists(pk) AND attribute_not_exists(readAt)").build()).build());
                    changed++;
                } catch (ConditionalCheckFailedException alreadyRead) {
                    // Another reader won the conditional transition.
                }
            }
        }
        return changed;
    }

    private static String encodeCursor(Map<String, AttributeValue> key) {
        try {
            return "v1." + encodePart(key, "pk") + "." + encodePart(key, "sk") + "."
                    + encodePart(key, "historyPk") + "." + encodePart(key, "historySk");
        } catch (RuntimeException invalid) {
            throw new IllegalStateException("DynamoDB returned an incomplete notification cursor.", invalid);
        }
    }

    private static Map<String, AttributeValue> decodeCursor(String cursor, UUID recipientId) {
        try {
            String[] parts = cursor.split("\\.", -1);
            if (parts.length != 5 || !"v1".equals(parts[0])) throw new IllegalArgumentException();
            String pk = decodePart(parts[1]);
            String sk = decodePart(parts[2]);
            String historyPk = decodePart(parts[3]);
            String historySk = decodePart(parts[4]);
            String expected = "USER#" + recipientId;
            if (!expected.equals(pk) || !expected.equals(historyPk) || !sk.startsWith("NOTIFICATION#") || historySk.isBlank()) {
                throw new IllegalArgumentException();
            }
            return Map.of("pk", AttributeValue.fromS(pk), "sk", AttributeValue.fromS(sk),
                    "historyPk", AttributeValue.fromS(historyPk), "historySk", AttributeValue.fromS(historySk));
        } catch (RuntimeException invalid) {
            throw new InvalidCursor();
        }
    }

    private static String encodePart(Map<String, AttributeValue> key, String name) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key.get(name).s().getBytes(StandardCharsets.UTF_8));
    }

    private static String decodePart(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
