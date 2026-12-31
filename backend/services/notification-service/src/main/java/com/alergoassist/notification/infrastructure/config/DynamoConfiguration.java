package com.alergoassist.notification.infrastructure.config;

import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

@Configuration(proxyBeanMethods = false)
class DynamoConfiguration {
    @Bean(destroyMethod = "close")
    DynamoDbClient dynamoDbClient(NotificationSettings settings) {
        var builder = DynamoDbClient.builder().region(Region.of(settings.dynamodb().region()));
        if (!settings.dynamodb().endpoint().isBlank()) {
            builder.endpointOverride(URI.create(settings.dynamodb().endpoint()))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }
        return builder.build();
    }

    @Bean
    DynamoDbEnhancedClient dynamoDbEnhancedClient(DynamoDbClient client) {
        return DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
    }

    @Bean
    DynamoDbTable<NotificationItem> notificationTable(DynamoDbEnhancedClient client, DynamoDbClient rawClient, NotificationSettings settings) {
        var table = client.table(settings.dynamodb().tableName(), TableSchema.fromBean(NotificationItem.class));
        if (settings.dynamodb().autoCreateTable()) createLocalTableIfMissing(rawClient, settings.dynamodb().tableName());
        return table;
    }

    @Bean
    DynamoDbTable<ReminderItem> reminderTable(DynamoDbEnhancedClient client, NotificationSettings settings) {
        return client.table(settings.dynamodb().tableName(), TableSchema.fromBean(ReminderItem.class));
    }

    @Bean
    DynamoDbTable<DeliveryItem> deliveryTable(DynamoDbEnhancedClient client, NotificationSettings settings) {
        return client.table(settings.dynamodb().tableName(), TableSchema.fromBean(DeliveryItem.class));
    }

    private void createLocalTableIfMissing(DynamoDbClient client, String name) {
        try {
            client.createTable(CreateTableRequest.builder().tableName(name)
                    .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("unreadPk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("unreadSk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("historyPk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("historySk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("duePk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("dueSk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("deliveryPk").attributeType(ScalarAttributeType.S).build(),
                            AttributeDefinition.builder().attributeName("deliverySk").attributeType(ScalarAttributeType.S).build())
                    .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                            KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                    .globalSecondaryIndexes(GlobalSecondaryIndex.builder().indexName("UnreadIndex")
                                    .keySchema(KeySchemaElement.builder().attributeName("unreadPk").keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName("unreadSk").keyType(KeyType.RANGE).build())
                                    .projection(p -> p.projectionType("ALL"))
                                    .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                            GlobalSecondaryIndex.builder().indexName("HistoryIndex")
                                    .keySchema(KeySchemaElement.builder().attributeName("historyPk").keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName("historySk").keyType(KeyType.RANGE).build())
                                    .projection(p -> p.projectionType("ALL"))
                                    .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                            GlobalSecondaryIndex.builder().indexName("ReminderDueIndex")
                                    .keySchema(KeySchemaElement.builder().attributeName("duePk").keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName("dueSk").keyType(KeyType.RANGE).build())
                                    .projection(p -> p.projectionType("ALL"))
                                    .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                            GlobalSecondaryIndex.builder().indexName("DeliveryIndex")
                                    .keySchema(KeySchemaElement.builder().attributeName("deliveryPk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("deliverySk").keyType(KeyType.RANGE).build())
                                    .projection(p -> p.projectionType("ALL"))
                                    .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build())
                    .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build());
        } catch (ResourceInUseException ignored) { }
    }
}
