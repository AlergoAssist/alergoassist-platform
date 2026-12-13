package com.alergoassist.appointment.infrastructure.adapter.out.messaging;

import com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresOutbox;
import com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresOutbox.Claim;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "appointment.messaging.enabled", havingValue = "true")
class OutboxPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int LEASE_SECONDS = 60;
    private static final int MAX_ATTEMPTS = 8;
    private static final int PER_POLL = 12;
    private final PostgresOutbox store;
    private final BrokerPublisher broker;
    private final MeterRegistry metrics;

    OutboxPublisher(PostgresOutbox store, BrokerPublisher broker, MeterRegistry metrics) {
        this.store = store;
        this.broker = broker;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${appointment.messaging.poll-delay}")
    void publishPending() {
        if (store.expireExhausted(MAX_ATTEMPTS) > 0) {
            LOG.error("Appointment outbox retained events whose final delivery lease expired.");
        }
        for (int i = 0; i < PER_POLL && !Thread.currentThread().isInterrupted(); i++) {
            var claim = store.claim(LEASE_SECONDS, MAX_ATTEMPTS);
            if (claim.isEmpty()) {
                return;
            }
            publish(claim.get());
        }
    }

    private void publish(Claim claim) {
        try {
            broker.publish(claim);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception unconfirmed) {
            boolean failed = claim.attempts() >= MAX_ATTEMPTS;
            if (store.deliveryFailed(claim, MAX_ATTEMPTS, 1 << Math.min(claim.attempts(), 8))) {
                count(claim, failed ? "failed" : "retry");
                if (failed) {
                    LOG.error("Appointment outbox exhausted delivery attempts for {}.", claim.transport());
                }
            }
            return;
        }
        if (store.published(claim)) {
            count(claim, "published");
        }
    }

    private void count(Claim claim, String outcome) {
        metrics.counter("appointment.outbox.delivery", "transport", claim.transport().name(), "outcome", outcome)
                .increment();
    }
}
