package com.alergoassist.consultation.infrastructure.adapter.out.messaging;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class ConsultationKafkaIntegrationTests {
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.16");
    static final KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void setup() {
        postgres.start(); kafka.start();
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    @AfterAll
    static void stop() { kafka.stop(); postgres.stop(); }

    @Test
    void publishesOutboxAndMarksOnlyTheLeasedRow() {
        String topic = "consultation.events." + UUID.randomUUID();
        UUID consultation = UUID.randomUUID(); UUID event = UUID.randomUUID(); UUID appointment = UUID.randomUUID();
        jdbc.update("INSERT INTO consultations (id,appointment_id,patient_id,doctor_id,status,started_at,completed_at,created_at,updated_at,version) VALUES (?,?,?,?, 'COMPLETED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1)", consultation, appointment, UUID.randomUUID(), UUID.randomUUID());
        String payload = "{\"eventId\":\"" + event + "\",\"eventType\":\"ConsultationCompleted\",\"eventVersion\":1,\"aggregateId\":\"" + consultation + "\",\"occurredAt\":\"2026-01-01T00:00:00Z\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"payload\":{\"consultationId\":\"" + consultation + "\",\"appointmentId\":\"" + appointment + "\",\"patientId\":\"" + UUID.randomUUID() + "\",\"doctorId\":\"" + UUID.randomUUID() + "\",\"completedAt\":\"2026-01-01T00:00:00Z\",\"version\":1}}";
        jdbc.update("INSERT INTO consultation_outbox (id,consultation_id,event_type,event_version,payload,correlation_id,occurred_at,available_at) VALUES (?,?, 'ConsultationCompleted',1,CAST(? AS jsonb),?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", event, consultation, payload, UUID.randomUUID());
        var publisher = new ConsultationOutboxPublisher(jdbc, new ObjectMapper(), new SimpleMeterRegistry(), kafka.getBootstrapServers(), topic, "PLAINTEXT");
        publisher.publishPending();
        publisher.close();
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM consultation_outbox WHERE id=?", Boolean.class, event)).isTrue();
        var props = new Properties(); props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()); props.put(ConsumerConfig.GROUP_ID_CONFIG, UUID.randomUUID().toString()); props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"); props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class); props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (var consumer = new KafkaConsumer<String,String>(props)) { consumer.subscribe(List.of(topic)); var records = consumer.poll(Duration.ofSeconds(10)); assertThat(records.count()).isEqualTo(1); assertThat(records.iterator().next().value()).contains(event.toString(), "ConsultationCompleted"); }
    }

    @Test
    void reclaimsExpiredLeaseBeforePublishing() {
        String topic = "consultation.events." + UUID.randomUUID();
        UUID consultation = UUID.randomUUID(); UUID event = UUID.randomUUID(); UUID appointment = UUID.randomUUID();
        jdbc.update("INSERT INTO consultations (id,appointment_id,patient_id,doctor_id,status,started_at,completed_at,created_at,updated_at,version) VALUES (?,?,?,?, 'COMPLETED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1)", consultation, appointment, UUID.randomUUID(), UUID.randomUUID());
        String payload = "{\"eventId\":\"" + event + "\",\"eventType\":\"ConsultationCompleted\",\"eventVersion\":1,\"aggregateId\":\"" + consultation + "\",\"occurredAt\":\"2026-01-01T00:00:00Z\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"payload\":{\"consultationId\":\"" + consultation + "\",\"appointmentId\":\"" + appointment + "\",\"patientId\":\"" + UUID.randomUUID() + "\",\"doctorId\":\"" + UUID.randomUUID() + "\",\"completedAt\":\"2026-01-01T00:00:00Z\",\"version\":1}}";
        jdbc.update("INSERT INTO consultation_outbox (id,consultation_id,event_type,event_version,payload,correlation_id,occurred_at,available_at,lease_token,lease_until) VALUES (?,?, 'ConsultationCompleted',1,CAST(? AS jsonb),?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,CURRENT_TIMESTAMP-INTERVAL '1 minute')", event, consultation, payload, UUID.randomUUID(), UUID.randomUUID());
        var publisher = new ConsultationOutboxPublisher(jdbc, new ObjectMapper(), new SimpleMeterRegistry(), kafka.getBootstrapServers(), topic, "PLAINTEXT");
        publisher.publishPending();
        publisher.close();
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM consultation_outbox WHERE id=?", Boolean.class, event)).isTrue();
    }

    @Test
    void retriesAfterKafkaTemporaryUnavailability() {
        String topic = "consultation.events." + UUID.randomUUID();
        UUID consultation = UUID.randomUUID(); UUID event = UUID.randomUUID(); UUID appointment = UUID.randomUUID();
        jdbc.update("INSERT INTO consultations (id,appointment_id,patient_id,doctor_id,status,started_at,completed_at,created_at,updated_at,version) VALUES (?,?,?,?, 'COMPLETED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1)", consultation, appointment, UUID.randomUUID(), UUID.randomUUID());
        String payload = "{\"eventId\":\"" + event + "\",\"eventType\":\"ConsultationCompleted\",\"eventVersion\":1,\"aggregateId\":\"" + consultation + "\"}";
        jdbc.update("INSERT INTO consultation_outbox (id,consultation_id,event_type,event_version,payload,correlation_id,occurred_at,available_at) VALUES (?,?, 'ConsultationCompleted',1,CAST(? AS jsonb),?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", event, consultation, payload, UUID.randomUUID());

        var unavailable = new ConsultationOutboxPublisher(jdbc, new ObjectMapper(), new SimpleMeterRegistry(), "127.0.0.1:1", topic, "PLAINTEXT");
        unavailable.publishPending();
        unavailable.close();
        assertThat(jdbc.queryForObject("SELECT published_at IS NULL FROM consultation_outbox WHERE id=?", Boolean.class, event)).isTrue();
        assertThat(jdbc.queryForObject("SELECT last_error FROM consultation_outbox WHERE id=?", String.class, event)).isEqualTo("DELIVERY_FAILED");

        jdbc.update("UPDATE consultation_outbox SET available_at=CURRENT_TIMESTAMP WHERE id=?", event);
        var recovered = new ConsultationOutboxPublisher(jdbc, new ObjectMapper(), new SimpleMeterRegistry(), kafka.getBootstrapServers(), topic, "PLAINTEXT");
        recovered.publishPending();
        recovered.close();
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM consultation_outbox WHERE id=?", Boolean.class, event)).isTrue();
    }
}
