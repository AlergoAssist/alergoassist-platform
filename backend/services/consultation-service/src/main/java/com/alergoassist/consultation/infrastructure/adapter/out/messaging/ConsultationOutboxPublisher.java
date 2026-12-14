package com.alergoassist.consultation.infrastructure.adapter.out.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "consultation.kafka.enabled", havingValue = "true")
class ConsultationOutboxPublisher {
    private final JdbcTemplate jdbc; private final ObjectMapper json; private final KafkaProducer<String,String> kafka; private final String topic; private final MeterRegistry metrics;
    ConsultationOutboxPublisher(JdbcTemplate jdbc, ObjectMapper json, MeterRegistry metrics, @Value("${consultation.kafka.bootstrap}") String bootstrap, @Value("${consultation.kafka.topic}") String topic, @Value("${consultation.kafka.protocol}") String protocol) {
        if (bootstrap.isBlank() || topic.isBlank()) throw new IllegalArgumentException("Consultation Kafka destination is required.");
        this.jdbc=jdbc; this.json=json; this.topic=topic; this.metrics=metrics;
        if (!Set.of("PLAINTEXT", "SSL").contains(protocol)) throw new IllegalArgumentException("Unsupported Kafka protocol.");
        kafka=new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,bootstrap,CommonClientConfigs.SECURITY_PROTOCOL_CONFIG,protocol,ProducerConfig.ACKS_CONFIG,"all",ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG,true,ProducerConfig.RETRIES_CONFIG,1,ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG,5000,ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG,8000,ProducerConfig.MAX_BLOCK_MS_CONFIG,5000),new StringSerializer(),new StringSerializer());
    }
    @Scheduled(fixedDelayString="${CONSULTATION_OUTBOX_POLL_DELAY:1s}")
    void publishPending(){
        for (int count=0; count<10; count++) {
            var claim = claim();
            if (claim.isEmpty()) return;
            publish(claim.get());
        }
    }

    private java.util.Optional<Claim> claim() {
        UUID token=UUID.randomUUID();
        List<Claim> rows=jdbc.query("""
                UPDATE consultation_outbox SET lease_token=?, lease_until=CURRENT_TIMESTAMP + INTERVAL '60 seconds', attempts=attempts+1
                WHERE id=(SELECT id FROM consultation_outbox
                    WHERE published_at IS NULL AND failed_at IS NULL AND available_at <= CURRENT_TIMESTAMP
                      AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP)
                    ORDER BY occurred_at,id FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING id, payload::text, attempts
                """, (rs,n) -> new Claim(rs.getObject(1,UUID.class), token, rs.getString(2), rs.getInt(3)), token);
        return rows.stream().findFirst();
    }

    private void publish(Claim claim) {
        try {
            var event=json.readTree(claim.payload());
            kafka.send(new ProducerRecord<>(topic,event.path("aggregateId").asString(),claim.payload())).get(8,TimeUnit.SECONDS);
            if (jdbc.update("UPDATE consultation_outbox SET published_at=CURRENT_TIMESTAMP, lease_token=NULL, lease_until=NULL WHERE id=? AND lease_token=? AND published_at IS NULL",claim.id(),claim.token())==1) metrics.counter("consultation.outbox.published").increment();
        } catch(Exception failure) {
            jdbc.update("UPDATE consultation_outbox SET last_error='DELIVERY_FAILED', available_at=CURRENT_TIMESTAMP + INTERVAL '30 seconds', failed_at=CASE WHEN attempts >= 8 THEN CURRENT_TIMESTAMP ELSE NULL END, lease_token=NULL, lease_until=NULL WHERE id=? AND lease_token=? AND published_at IS NULL",claim.id(),claim.token());
            metrics.counter("consultation.outbox.failed").increment();
        }
    }

    private record Claim(UUID id, UUID token, String payload, int attempts) {}
    @jakarta.annotation.PreDestroy void close(){kafka.close(Duration.ofSeconds(2));}
}
