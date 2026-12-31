package com.alergoassist.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.alergoassist.notification.application.AppointmentReminderHandler;
import com.alergoassist.notification.infrastructure.adapter.in.messaging.AppointmentMessagingListeners;
import com.alergoassist.notification.infrastructure.adapter.out.DynamoReminderRepository;
import com.alergoassist.notification.infrastructure.config.ReminderItem;
import com.rabbitmq.client.ConnectionFactory;
import java.time.Duration;
import java.util.Properties;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

class AppointmentBrokerIntegrationTests {
    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.2.9"));
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID APPOINTMENT = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID DOCTOR = UUID.randomUUID();
    private static final String QUEUE = "notification-test-" + UUID.randomUUID();

    @BeforeAll static void start() { KAFKA.start(); RABBIT.start(); }
    @AfterAll static void stop() { RABBIT.stop(); KAFKA.stop(); }

    @Test
    void consumesSyntheticAppointmentMessagesFromBothDisposableBrokers() throws Exception {
        var repository = Mockito.mock(DynamoReminderRepository.class);
        var listeners = new AppointmentMessagingListeners(new AppointmentReminderHandler(repository, new ObjectMapper()));
        String raw = envelope("AppointmentReminderRequested", "{\"patientId\":\"" + PATIENT
                + "\",\"doctorId\":\"" + DOCTOR + "\",\"startAt\":\"2027-01-01T12:00:00Z\",\"appointmentVersion\":2,\"action\":\"UPSERT\"}");
        String topic = "notification-test-" + UUID.randomUUID();

        try (var producer = new KafkaProducer<String, String>(kafkaProducerProperties())) {
            producer.send(new ProducerRecord<>(topic, raw)).get();
        }
        try (var consumer = new KafkaConsumer<String, String>(kafkaConsumerProperties())) {
            consumer.subscribe(java.util.List.of(topic));
            var records = consumer.poll(Duration.ofSeconds(10));
            assertThat(records).hasSize(1);
            listeners.appointmentEvent(records.iterator().next().value());
        }

        var rabbit = new ConnectionFactory();
        rabbit.setUri(RABBIT.getAmqpUrl());
        try (var connection = rabbit.newConnection(); var channel = connection.createChannel()) {
            channel.queueDeclare(QUEUE + ".dlq", true, false, false, null);
            channel.queueDeclare(QUEUE, true, false, false, Map.of("x-dead-letter-exchange", "",
                    "x-dead-letter-routing-key", QUEUE + ".dlq"));
            channel.basicPublish("", QUEUE, null, raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var message = channel.basicGet(QUEUE, true);
            assertThat(message).isNotNull();
            listeners.reminderRequest(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8));
        }
        verify(repository, times(8)).apply(any(ReminderItem.class));
    }

    private static Properties kafkaProducerProperties() {
        var p = new Properties(); p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class); p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class); return p;
    }
    private static Properties kafkaConsumerProperties() {
        var p = new Properties(); p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()); p.put(ConsumerConfig.GROUP_ID_CONFIG, "notification-test-" + UUID.randomUUID()); p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"); p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class); p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class); return p;
    }
    private static String envelope(String type, String payload) {
        return "{\"eventId\":\"" + EVENT + "\",\"eventType\":\"" + type + "\",\"eventVersion\":1,\"aggregateId\":\"" + APPOINTMENT + "\",\"occurredAt\":\"2026-12-30T00:00:00Z\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"payload\":" + payload + "}";
    }
}
