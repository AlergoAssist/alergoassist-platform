package com.alergoassist.appointment.infrastructure.adapter.out.messaging;

import com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresOutbox;
import com.rabbitmq.client.ConnectionFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OutboxDeliveryTests {

    private static final String TOPIC = "appointment.events.v1";
    private static final String QUEUE = "notification.appointment-reminders.v1";
    private static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:16.16");
    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.2.9"));
    private static java.nio.file.Path key;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private PostgresOutbox outbox;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Startables.deepStart(DB, KAFKA, RABBIT).join();
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        key = Files.createTempFile("appointment-outbox-public-", ".pem");
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        Files.writeString(key, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(generator.generateKeyPair().getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n");
        registry.add("appointment.security.public-key-path", key::toString);
    }

    @AfterAll
    static void removeKey() throws Exception {
        if (key != null) {
            Files.deleteIfExists(key);
        }
    }

    @Test
    void deliversOrderedKafkaEventsAndRetriesUnroutableRabbitWhilePreservingEventIds() throws Exception {
        UUID appointment = fixture();
        UUID correlation = UUID.randomUUID();
        UUID created = enqueue(appointment, correlation, "KAFKA", "AppointmentCreated", 0);
        UUID rescheduled = enqueue(appointment, correlation, "KAFKA", "AppointmentRescheduled", 1);
        UUID changed = enqueue(appointment, correlation, "KAFKA", "AppointmentStatusChanged", 2);
        UUID cancelled = enqueue(appointment, correlation, "KAFKA", "AppointmentCancelled", 3);
        UUID reminder = enqueue(appointment, correlation, "RABBITMQ", "AppointmentReminderRequested", 0);
        UUID invalidate = enqueue(appointment, correlation, "RABBITMQ", "AppointmentReminderRequested", 3);
        var factory = new ConnectionFactory();
        factory.setUri(RABBIT.getAmqpUrl());
        try (var publisher = new BrokerPublisher(json, KAFKA.getBootstrapServers(), "PLAINTEXT", TOPIC,
                RABBIT.getAmqpUrl(), "", QUEUE, false);
             var connection = factory.newConnection();
             var channel = connection.createChannel();
             var consumer = new KafkaConsumer<String, String>(Map.of(
                     ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                     ConsumerConfig.GROUP_ID_CONFIG, UUID.randomUUID().toString(),
                     ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
             ), new StringDeserializer(), new StringDeserializer())) {
            var worker = new OutboxPublisher(outbox, publisher, new SimpleMeterRegistry());
            worker.publishPending();

            assertThat(stats(reminder)).containsEntry("attempts", 1).containsEntry("published_at", null)
                    .containsEntry("last_error", "BROKER_UNCONFIRMED");
            assertThat(stats(invalidate)).containsEntry("attempts", 0);
            assertThat(jdbc.queryForObject("SELECT available_at > CURRENT_TIMESTAMP FROM outbox_events WHERE id = ?",
                    Boolean.class, reminder)).isTrue();

            consumer.subscribe(List.of(TOPIC));
            var ids = new ArrayList<UUID>();
            var deadline = Instant.now().plusSeconds(20);
            while (ids.size() < 4 && Instant.now().isBefore(deadline)) {
                for (var record : consumer.poll(Duration.ofMillis(300))) {
                    assertThat(record.key()).isEqualTo(appointment.toString());
                    var event = json.readTree(record.value());
                    assertThat(event.path("correlationId").asString()).isEqualTo(correlation.toString());
                    assertThat(event.path("eventVersion").asInt()).isEqualTo(1);
                    assertThat(event.path("aggregateId").asString()).isEqualTo(appointment.toString());
                    ids.add(UUID.fromString(event.path("eventId").asString()));
                }
            }
            assertThat(ids).containsExactly(created, rescheduled, changed, cancelled);
            assertThat(stats(cancelled).get("published_at")).isNotNull();

            channel.queueDeclare(QUEUE, true, false, false, null);
            jdbc.update("UPDATE outbox_events SET available_at = CURRENT_TIMESTAMP WHERE id = ?", reminder);
            worker.publishPending();
            var first = channel.basicGet(QUEUE, true);
            var second = channel.basicGet(QUEUE, true);
            assertThat(first.getProps().getMessageId()).isEqualTo(reminder.toString());
            assertThat(second.getProps().getMessageId()).isEqualTo(invalidate.toString());
            assertThat(json.readTree(second.getBody()).path("payload").path("action").asString()).isEqualTo("CANCEL");
            assertThat(stats(reminder)).containsEntry("attempts", 2);
            assertThat(stats(invalidate).get("published_at")).isNotNull();

            UUID recoveringAppointment = fixture();
            UUID recovering = enqueue(recoveringAppointment, correlation, "RABBITMQ", "AppointmentReminderRequested", 0);
            var firstLease = outbox.claim(60, 8).orElseThrow();
            assertThat(firstLease.event().eventId()).isEqualTo(recovering);
            assertThat(outbox.claim(60, 8)).isEmpty();
            publisher.publish(firstLease);
            // Simulate process loss after the broker confirmed but before PostgreSQL was updated.
            jdbc.update("UPDATE outbox_events SET lease_until = CURRENT_TIMESTAMP WHERE id = ?", recovering);
            worker.publishPending();
            assertThat(outbox.published(firstLease)).isFalse();
            assertThat(channel.basicGet(QUEUE, true).getProps().getMessageId()).isEqualTo(recovering.toString());
            assertThat(channel.basicGet(QUEUE, true).getProps().getMessageId()).isEqualTo(recovering.toString());
            assertThat(channel.basicGet(QUEUE, true)).isNull();
        }
    }

    private Map<String, Object> stats(UUID event) {
        return jdbc.queryForMap("SELECT attempts, published_at, last_error FROM outbox_events WHERE id = ?", event);
    }

    private UUID fixture() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO appointments (id, patient_id, doctor_id, assignment_id, starts_at, ends_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '45 minutes')
                """, id, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return id;
    }

    private UUID enqueue(UUID appointment, UUID correlation, String transport, String type, int sequence) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO outbox_events (id, appointment_id, event_type, schema_version, payload, transport,
                    event_sequence, correlation_id)
                VALUES (?, ?, ?, 1, CAST(? AS jsonb), ?, ?, ?)
                """, id, appointment, type, json.writeValueAsString(Map.of("action", sequence == 3 ? "CANCEL" : "UPSERT")),
                transport, sequence, correlation);
        return id;
    }
}
