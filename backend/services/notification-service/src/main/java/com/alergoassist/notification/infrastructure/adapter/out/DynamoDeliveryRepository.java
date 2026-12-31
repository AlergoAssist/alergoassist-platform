package com.alergoassist.notification.infrastructure.adapter.out;

import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

@Repository
public class DynamoDeliveryRepository {
    private final DynamoDbTable<DeliveryItem> table;
    public DynamoDeliveryRepository(DynamoDbTable<DeliveryItem> table) { this.table = table; }
    public Optional<DeliveryItem> find(UUID id) { return Optional.ofNullable(table.getItem(GetItemEnhancedRequest.builder().key(Key.builder().partitionValue("DELIVERY#" + id).sortValue("STATE").build()).consistentRead(true).build())); }
    public Optional<DeliveryItem> claim(UUID id) {
        var current = find(id);
        if (current.isEmpty() || !("PENDING".equals(current.get().getStatus()) || "RETRYABLE".equals(current.get().getStatus()))) return Optional.empty();
        String previousStatus = current.get().getStatus();
        int previousAttempts = current.get().getAttempts();
        var item = current.get(); item.setStatus("PROCESSING"); item.setAttempts(previousAttempts + 1);
        try {
            return Optional.of(table.updateItem(UpdateItemEnhancedRequest.builder(DeliveryItem.class).item(item)
                    .conditionExpression(Expression.builder().expression("(attribute_exists(pk) AND #status = :status AND attempts = :attempts)")
                            .expressionNames(java.util.Map.of("#status", "status"))
                            .expressionValues(java.util.Map.of(":status", software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS(previousStatus),
                                    ":attempts", software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromN(Integer.toString(previousAttempts)))).build()).build()));
        } catch (ConditionalCheckFailedException busy) { return Optional.empty(); }
    }
    public void save(DeliveryItem item) {
        item.setUpdatedAt(java.time.Instant.now());
        item.setDeliveryPk("DELIVERY_STATUS#" + item.getStatus());
        item.setDeliverySk(item.getUpdatedAt().toString() + "#" + item.getPk().substring("DELIVERY#".length()));
        table.putItem(item);
    }
    public boolean saveIfAbsent(DeliveryItem item) {
        try { table.putItem(PutItemEnhancedRequest.builder(DeliveryItem.class).item(item)
                .conditionExpression(Expression.builder().expression("attribute_not_exists(pk)").build()).build()); return true; }
        catch (ConditionalCheckFailedException duplicate) { return false; }
    }
    public java.util.List<DeliveryItem> recent(String status, int limit) {
        return table.index("DeliveryIndex").query(QueryEnhancedRequest.builder().queryConditional(
                software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional.keyEqualTo(Key.builder().partitionValue("DELIVERY_STATUS#" + status).build()))
                .scanIndexForward(false).limit(Math.min(100, Math.max(1, limit))).build()).iterator().next().items();
    }
}
