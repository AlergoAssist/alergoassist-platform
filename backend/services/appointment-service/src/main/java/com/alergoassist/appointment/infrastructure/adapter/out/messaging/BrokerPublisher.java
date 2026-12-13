package com.alergoassist.appointment.infrastructure.adapter.out.messaging;

import com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresOutbox.Claim;
import com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresOutbox.Transport;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "appointment.messaging.enabled", havingValue = "true")
class BrokerPublisher implements AutoCloseable {

    private static final int CONFIRM_TIMEOUT_MS = 8_000;
    private final KafkaProducer<String, String> kafka;
    private final ConnectionFactory rabbitFactory;
    private final String topic;
    private final String exchange;
    private final String routingKey;
    private final boolean declareLocalQueue;
    private final ObjectMapper json;
    private Connection rabbit;

    BrokerPublisher(ObjectMapper json,
                    @Value("${appointment.messaging.kafka-bootstrap}") String bootstrap,
                    @Value("${appointment.messaging.kafka-protocol}") String protocol,
                    @Value("${appointment.messaging.kafka-topic}") String topic,
                    @Value("${appointment.messaging.rabbit-uri}") String rabbitUri,
                    @Value("${appointment.messaging.rabbit-exchange}") String exchange,
                    @Value("${appointment.messaging.rabbit-routing-key}") String routingKey,
                    @Value("${appointment.messaging.declare-local-queue}") boolean declareLocalQueue)
            throws java.security.GeneralSecurityException, java.net.URISyntaxException {
        if (bootstrap.isBlank() || topic.isBlank() || rabbitUri.isBlank() || routingKey.isBlank()
                || !Set.of("PLAINTEXT", "SSL").contains(protocol) || (declareLocalQueue && !exchange.isEmpty())) {
            throw new IllegalArgumentException("Appointment broker destinations must be configured.");
        }
        this.json = json;
        this.topic = topic;
        this.exchange = exchange;
        this.routingKey = routingKey;
        this.declareLocalQueue = declareLocalQueue;
        rabbitFactory = new ConnectionFactory();
        try {
            rabbitFactory.setUri(rabbitUri);
        } catch (java.net.URISyntaxException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Appointment RabbitMQ URI is invalid.");
        }
        if (rabbitFactory.isSSL()) {
            rabbitFactory.useSslProtocol(SSLContext.getDefault());
            rabbitFactory.enableHostnameVerification();
        }
        rabbitFactory.setAutomaticRecoveryEnabled(false);
        rabbitFactory.setConnectionTimeout(3_000);
        rabbitFactory.setHandshakeTimeout(3_000);
        rabbitFactory.setChannelRpcTimeout(5_000);
        kafka = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, protocol,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 3_000,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, CONFIRM_TIMEOUT_MS
        ), new StringSerializer(), new StringSerializer());
    }

    void publish(Claim claim) throws Exception {
        var event = claim.event();
        if (claim.transport() == Transport.KAFKA) {
            var record = new ProducerRecord<>(topic, event.aggregateId().toString(), json.writeValueAsString(event));
            kafka.send(record).get(CONFIRM_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return;
        }
        if (rabbit == null || !rabbit.isOpen()) {
            rabbit = rabbitFactory.newConnection("appointment-outbox");
        }
        var channel = rabbit.createChannel();
        try {
            if (declareLocalQueue) {
                channel.queueDeclare(routingKey, true, false, false, null);
            }
            var returned = new AtomicBoolean();
            channel.addReturnListener(message -> returned.set(true));
            channel.confirmSelect();
            var properties = new AMQP.BasicProperties.Builder().contentType("application/json").deliveryMode(2)
                    .messageId(event.eventId().toString()).correlationId(event.correlationId().toString())
                    .type(event.eventType()).build();
            channel.basicPublish(exchange, routingKey, true, properties, json.writeValueAsBytes(event));
            channel.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            if (returned.get()) {
                throw new IllegalStateException("No notification queue accepted the reminder.");
            }
        } finally {
            channel.abort();
        }
    }

    @Override
    @PreDestroy
    public void close() {
        kafka.close(Duration.ofSeconds(2));
        if (rabbit != null && rabbit.isOpen()) {
            rabbit.abort(2_000);
        }
    }
}
