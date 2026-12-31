package com.alergoassist.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.rabbitmq.client.ConnectionFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(classes = NotificationServiceApplication.class, properties = {
        "server.port=0", "springdoc.api-docs.enabled=false", "springdoc.swagger-ui.enabled=false",
        "notification.messaging.enabled=true", "notification.messaging.allow-plaintext=true",
        "notification.contact.enabled=false", "notification.mail.enabled=false"
})
class AppointmentSpringListenerIntegrationTests {
    private static final String TOPIC = "appointment.events.v1";
    private static final String QUEUE = "notification-spring-" + UUID.randomUUID();
    private static final Path PUBLIC_KEY = publicKey();
    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.2.9"));
    private static final GenericContainer<?> DYNAMO = new GenericContainer<>("amazon/dynamodb-local:2.6.1")
            .withCommand("-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb").withExposedPorts(8000);
    static { KAFKA.start(); RABBIT.start(); DYNAMO.start(); }

    @Autowired private DynamoReminderRepository reminders;
    @Autowired private KafkaListenerEndpointRegistry kafkaListeners;
    @Autowired private RabbitListenerEndpointRegistry rabbitListeners;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("notification.dynamodb.endpoint", () -> "http://" + DYNAMO.getHost() + ":" + DYNAMO.getMappedPort(8000));
        registry.add("notification.dynamodb.auto-create-table", () -> true);
        registry.add("notification.security.public-key-path", PUBLIC_KEY::toString);
        registry.add("notification.security.issuer", () -> "urn:test:identity");
        registry.add("notification.security.audience", () -> "alergoassist-api");
        registry.add("notification.security.service-audience", () -> "alergoassist-notifications-internal");
        registry.add("notification.security.service-principal-id", () -> UUID.randomUUID().toString());
        registry.add("notification.security.allowed-origins", () -> "http://localhost:5173");
        registry.add("notification.messaging.kafka-bootstrap", KAFKA::getBootstrapServers);
        registry.add("notification.messaging.kafka-topic", () -> TOPIC);
        registry.add("notification.messaging.kafka-group", () -> "notification-test-" + UUID.randomUUID());
        registry.add("notification.messaging.rabbit-uri", RABBIT::getAmqpUrl);
        registry.add("notification.messaging.rabbit-queue", () -> QUEUE);
        registry.add("notification.messaging.rabbit-routing-key", () -> QUEUE);
    }

    @Test
    void consumesThroughRegisteredSpringListenersAndRoutesInvalidRabbitToDlq() throws Exception {
        await(() -> kafkaListeners.getListenerContainers().stream().allMatch(container -> container.isRunning())
                && rabbitListeners.getListenerContainers().stream().allMatch(container -> container.isRunning()));
        UUID appointment = UUID.randomUUID();
        String valid = envelope(appointment, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        try (var producer = new KafkaProducer<String, String>(kafkaProperties())) {
            producer.send(new ProducerRecord<>(TOPIC, valid)).get();
        }
        await(() -> reminders.find(appointment.toString(), "24H", "IN_APP") != null);

        var rabbit = new ConnectionFactory(); rabbit.setUri(RABBIT.getAmqpUrl());
        try (var connection = rabbit.newConnection(); var channel = connection.createChannel()) {
            channel.basicPublish("", QUEUE, null, "{\"eventType\":\"invalid\"}".getBytes(StandardCharsets.UTF_8));
        }
        await(() -> {
            try (var connection = rabbit.newConnection(); var channel = connection.createChannel()) {
                return channel.messageCount(QUEUE + ".dlq") > 0;
            }
        });
        assertThat(reminders.find(appointment.toString(), "24H", "IN_APP")).isNotNull();
    }

    @AfterAll static void stop() { DYNAMO.stop(); RABBIT.stop(); KAFKA.stop(); }

    private static Properties kafkaProperties() {
        var properties = new Properties(); properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class); return properties;
    }

    private static String envelope(UUID appointment, UUID patient, UUID doctor, UUID event) {
        return "{\"eventId\":\"" + event + "\",\"eventType\":\"AppointmentReminderRequested\",\"eventVersion\":1,"
                + "\"aggregateId\":\"" + appointment + "\",\"payload\":{\"patientId\":\"" + patient
                + "\",\"doctorId\":\"" + doctor + "\",\"startAt\":\"2027-01-01T12:00:00Z\","
                + "\"appointmentVersion\":1,\"action\":\"UPSERT\"}}";
    }

    private static void await(Check check) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) { if (check.ok()) return; Thread.sleep(100); }
        throw new AssertionError("Timed out waiting for Spring listener effect.");
    }
    private interface Check { boolean ok() throws Exception; }

    private static Path publicKey() {
        try { var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
            RSAPublicKey key = (RSAPublicKey) generator.generateKeyPair().getPublic(); Path path = Files.createTempFile("notification-listener-", ".pem");
            Files.writeString(path, "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(key.getEncoded()) + "\n-----END PUBLIC KEY-----\n");
            path.toFile().deleteOnExit(); return path;
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
}
