package com.alergoassist.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.alergoassist.notification.application.DeliveryApplicationService;
import com.alergoassist.notification.application.PatientEmailClient;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import com.alergoassist.notification.infrastructure.config.NotificationSettings;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

class DeliveryMailpitIntegrationTests {
    static final GenericContainer<?> dynamo = new GenericContainer<>("amazon/dynamodb-local:2.6.1")
            .withCommand("-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb").withExposedPorts(8000);
    static final GenericContainer<?> mailpit = new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.21"))
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));
    static DynamoDbClient client;
    static DynamoDeliveryRepository repository;

    @BeforeAll static void start() {
        dynamo.start(); mailpit.start();
        client = DynamoDbClient.builder().endpointOverride(URI.create("http://" + dynamo.getHost() + ":" + dynamo.getMappedPort(8000)))
                .region(Region.US_EAST_1).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local"))).build();
        client.createTable(CreateTableRequest.builder().tableName("notifications")
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("deliveryPk").attributeType(ScalarAttributeType.S).build(), AttributeDefinition.builder().attributeName("deliverySk").attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .globalSecondaryIndexes(GlobalSecondaryIndex.builder().indexName("DeliveryIndex").keySchema(KeySchemaElement.builder().attributeName("deliveryPk").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("deliverySk").keyType(KeyType.RANGE).build()).projection(p -> p.projectionType("ALL")).provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build());
        var enhanced = DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
        DynamoDbTable<DeliveryItem> table = enhanced.table("notifications", TableSchema.fromBean(DeliveryItem.class));
        repository = new DynamoDeliveryRepository(table);
    }

    @AfterAll static void stop() { client.close(); mailpit.stop(); dynamo.stop(); }

    @Test
    void sendsOneSyntheticEmailAndKeepsDisabledAndMissingContactStates() throws Exception {
        var contacts = mock(PatientEmailClient.class);
        when(contacts.email(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic.patient@example.test");
        var sender = new JavaMailSenderImpl(); sender.setHost(mailpit.getHost()); sender.setPort(mailpit.getMappedPort(1025));
        var service = new DeliveryApplicationService(repository, contacts, sender, settings(true));
        var id = UUID.randomUUID(); repository.saveIfAbsent(DeliveryItem.pending(id, UUID.randomUUID(), UUID.randomUUID(), "1H", "Synthetic reminder", "Synthetic body"));
        assertThat(service.retry(id).getStatus()).isEqualTo("SENT");
        assertThat(service.retry(id).getStatus()).isEqualTo("SENT");
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + "/api/v1/messages")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200); assertThat(response.body()).contains("\"total\":1");

        var disabled = UUID.randomUUID(); repository.saveIfAbsent(DeliveryItem.pending(disabled, UUID.randomUUID(), UUID.randomUUID(), "24H", "Disabled", "Synthetic"));
        assertThat(new DeliveryApplicationService(repository, contacts, sender, settings(false)).retry(disabled).getStatus()).isEqualTo("PENDING");
        var missing = UUID.randomUUID(); repository.saveIfAbsent(DeliveryItem.pending(missing, UUID.randomUUID(), UUID.randomUUID(), "1H", "Missing", "Synthetic"));
        when(contacts.email(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        assertThat(service.retry(missing).getStatus()).isEqualTo("NOT_DELIVERABLE");
    }

    private static NotificationSettings settings(boolean enabled) {
        return new NotificationSettings(new NotificationSettings.Dynamodb("", "us-east-1", "notifications", false),
                new NotificationSettings.Security("", "", "", "", "", new String[0]),
                new NotificationSettings.Messaging(false, "", "", "", "", "", "", "", "PLAINTEXT", true),
                new NotificationSettings.Contact(false, "", "", "", "", "1s", "2s"),
                new NotificationSettings.Mail(enabled, "localhost", 1025, "no-reply@example.test", 3, "", "", false, false, "5s", "10s", ""));
    }
}
