package com.alergoassist.notification;

import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoNotificationRepository;
import com.alergoassist.notification.infrastructure.config.NotificationItem;
import com.alergoassist.notification.infrastructure.config.ReminderItem;
import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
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
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import static org.assertj.core.api.Assertions.assertThat;

class DynamoNotificationRepositoryTests {
    static final GenericContainer<?> dynamodb = new GenericContainer<>("amazon/dynamodb-local:2.6.1")
            .withCommand("-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb").withExposedPorts(8000);
    static DynamoDbClient client;
    static DynamoNotificationRepository repository;
    static DynamoReminderRepository reminders;
    static DynamoDeliveryRepository deliveries;

    @BeforeAll
    static void setUp() {
        dynamodb.start();
        client = DynamoDbClient.builder().endpointOverride(URI.create("http://" + dynamodb.getHost() + ":" + dynamodb.getMappedPort(8000)))
                .region(Region.US_EAST_1).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local"))).build();
        client.createTable(CreateTableRequest.builder().tableName("notifications")
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("unreadPk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("unreadSk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("historyPk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("historySk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("duePk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("dueSk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("deliveryPk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("deliverySk").attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .globalSecondaryIndexes(GlobalSecondaryIndex.builder().indexName("UnreadIndex").keySchema(KeySchemaElement.builder().attributeName("unreadPk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("unreadSk").keyType(KeyType.RANGE).build()).projection(p -> p.projectionType("ALL")).provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                        GlobalSecondaryIndex.builder().indexName("HistoryIndex").keySchema(KeySchemaElement.builder().attributeName("historyPk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("historySk").keyType(KeyType.RANGE).build()).projection(p -> p.projectionType("ALL")).provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                        GlobalSecondaryIndex.builder().indexName("ReminderDueIndex").keySchema(KeySchemaElement.builder().attributeName("duePk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("dueSk").keyType(KeyType.RANGE).build()).projection(p -> p.projectionType("ALL")).provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build(),
                        GlobalSecondaryIndex.builder().indexName("DeliveryIndex").keySchema(KeySchemaElement.builder().attributeName("deliveryPk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("deliverySk").keyType(KeyType.RANGE).build()).projection(p -> p.projectionType("ALL")).provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build());
        DynamoDbEnhancedClient enhanced = DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
        DynamoDbTable<NotificationItem> table = enhanced.table("notifications", TableSchema.fromBean(NotificationItem.class));
        repository = new DynamoNotificationRepository(table);
        reminders = new DynamoReminderRepository(enhanced.table("notifications", TableSchema.fromBean(ReminderItem.class)));
        deliveries = new DynamoDeliveryRepository(enhanced.table("notifications", TableSchema.fromBean(DeliveryItem.class)));
    }

    @AfterAll
    static void tearDown() { client.close(); dynamodb.stop(); }

    @Test
    void conditionalIdempotencyPaginationAndReadStateAreReal() {
        var recipient = UUID.randomUUID();
        var patient = UUID.randomUUID();
        var notification = new Notification(UUID.nameUUIDFromBytes("event-1\0recipient\0IN_APP".getBytes()), recipient, "PatientAssigned", NotificationChannel.IN_APP,
                "Assigned", "Synthetic body", Instant.parse("2026-12-29T20:00:00Z"), null, "event-1", patient);
        assertThat(repository.saveIfAbsent(notification).created()).isTrue();
        assertThat(repository.saveIfAbsent(notification).created()).isFalse();
        assertThat(repository.findHistory(recipient, 10, null).items()).hasSize(1);
        assertThat(repository.countUnread(recipient)).isEqualTo(1);
        assertThat(repository.markRead(recipient, notification.id())).isTrue();
        assertThat(repository.countUnread(recipient)).isZero();
        assertThat(repository.find(recipient, notification.id()).orElseThrow().status().name()).isEqualTo("READ");
        assertThat(repository.find(recipient, notification.id()).orElseThrow().patientId()).isEqualTo(patient);
        var second = new Notification(UUID.nameUUIDFromBytes("event-2\0recipient\0IN_APP".getBytes()), recipient, "AppointmentReminder", NotificationChannel.IN_APP,
                "Reminder", "Synthetic body", Instant.parse("2026-12-29T20:02:00Z"), null, "event-2");
        repository.saveIfAbsent(second);
        assertThat(repository.countUnread(recipient)).isEqualTo(1);
        assertThat(repository.markAllRead(recipient)).isEqualTo(1);
        assertThat(repository.countUnread(recipient)).isZero();
        assertThat(repository.markAllRead(recipient)).isZero();
    }

    @Test
    void preservesIsolationAndCursorCompletenessAcrossPages() {
        var recipient = UUID.randomUUID();
        var otherRecipient = UUID.randomUUID();
        var base = Instant.parse("2026-12-29T21:00:00Z");
        for (int index = 0; index < 7; index++) {
            var notification = new Notification(UUID.randomUUID(), recipient, "Reminder", NotificationChannel.IN_APP,
                    "Reminder " + index, "Synthetic body", base.plusNanos(index * 100_000_000L), null, "page-" + index);
            repository.saveIfAbsent(notification);
        }
        var first = new Notification(UUID.randomUUID(), otherRecipient, "Reminder", NotificationChannel.IN_APP,
                "Other user", "Synthetic body", base.plusSeconds(1), null, "other");
        repository.saveIfAbsent(first);

        var all = new ArrayList<Notification>();
        String cursor = null;
        do {
            var page = repository.findHistory(recipient, 2, cursor);
            all.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor != null);

        assertThat(all).hasSize(7).doesNotHaveDuplicates();
        assertThat(all).isSortedAccordingTo(Comparator.comparing(Notification::createdAt).reversed());
        assertThat(repository.find(otherRecipient, all.get(0).id())).isEmpty();
        assertThat(repository.countUnread(otherRecipient)).isEqualTo(1);
        assertThatThrownBy(() -> repository.findHistory(recipient, 2, "malformed"))
                .isInstanceOf(com.alergoassist.notification.application.NotificationApplicationService.InvalidCursor.class);
    }

    @Test
    void concurrentRetriesKeepOneItemForOneIdempotencyKey() throws Exception {
        var recipient = UUID.randomUUID();
        var notification = new Notification(UUID.randomUUID(), recipient, "PatientAssigned", NotificationChannel.IN_APP,
                "Assigned", "Synthetic body", Instant.parse("2026-12-29T22:00:00Z"), null, "concurrent-event");
        try (var executor = Executors.newFixedThreadPool(6)) {
            var futures = List.of(1, 2, 3, 4, 5, 6).stream()
                    .map(ignored -> executor.submit(() -> repository.saveIfAbsent(notification))).toList();
            for (var future : futures) assertThat(future.get().notification().id()).isEqualTo(notification.id());
        }
        assertThat(repository.findHistory(recipient, 10, null).items()).hasSize(1);
    }

    @Test
    void reminderWritesAreConditionalAndVersioned() {
        var appointment = UUID.randomUUID();
        var patient = UUID.randomUUID();
        var doctor = UUID.randomUUID();
        var start = Instant.parse("2026-12-31T12:00:00Z");
        var first = ReminderItem.of(appointment, patient, doctor, doctor, "IN_APP", "24H", "UPSERT", 1,
                UUID.randomUUID(), start);
        assertThat(reminders.apply(first)).isTrue();
        assertThat(reminders.apply(first)).isFalse();
        var older = ReminderItem.of(appointment, patient, doctor, doctor, "IN_APP", "24H", "UPSERT", 0,
                UUID.randomUUID(), start);
        assertThat(reminders.apply(older)).isFalse();
        var newer = ReminderItem.of(appointment, patient, doctor, doctor, "IN_APP", "24H", "UPSERT", 2,
                UUID.randomUUID(), start.plusSeconds(60));
        assertThat(reminders.apply(newer)).isTrue();
        var cancelled = ReminderItem.of(appointment, patient, doctor, doctor, "IN_APP", "24H", "CANCEL", 3,
                UUID.randomUUID(), start.plusSeconds(60));
        assertThat(reminders.apply(cancelled)).isTrue();
        var sameVersionUpsert = ReminderItem.of(appointment, patient, doctor, doctor, "IN_APP", "24H", "UPSERT", 3,
                UUID.randomUUID(), start.plusSeconds(60));
        assertThat(reminders.apply(sameVersionUpsert)).isFalse();
        assertThat(reminders.find(appointment.toString(), "24H", "IN_APP").getAction()).isEqualTo("CANCEL");
        assertThat(reminders.find(appointment.toString(), "24H", "IN_APP").getDuePk()).isNull();
        assertThat(reminders.find(appointment.toString(), "24H", "IN_APP").getDueSk()).isNull();
    }

    @Test
    void retireDueAliasesReservedActionAttribute() {
        var appointment = UUID.randomUUID();
        var item = ReminderItem.of(appointment, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "IN_APP", "24H", "UPSERT", 1, UUID.randomUUID(), Instant.parse("2026-12-29T13:00:00Z"));
        assertThat(reminders.apply(item)).isTrue();
        assertThat(reminders.retireDue(item)).isTrue();
        var stored = reminders.find(appointment.toString(), "24H", "IN_APP");
        assertThat(stored.getDuePk()).isNull();
        assertThat(stored.getDueSk()).isNull();
    }

    @Test
    void deliveryClaimIsStrongAndOnlyOneConcurrentWorkerWins() throws Exception {
        var id = UUID.randomUUID();
        var item = DeliveryItem.pending(id, UUID.randomUUID(), UUID.randomUUID(), "1H", "Synthetic", "Synthetic body");
        assertThat(deliveries.saveIfAbsent(item)).isTrue();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = List.of(1, 2).stream().map(i -> executor.submit(() -> deliveries.claim(id))).toList();
            var claimed = results.stream().map(f -> { try { return f.get(); } catch (Exception e) { throw new RuntimeException(e); } })
                    .filter(java.util.Optional::isPresent).count();
            assertThat(claimed).isEqualTo(1);
        }
        assertThat(deliveries.find(id).orElseThrow().getStatus()).isEqualTo("PROCESSING");
    }
}
