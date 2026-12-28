package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.infrastructure.adapter.out.persistence.JpaOutboxRepository.Claim;
import com.alergoassist.patient.infrastructure.config.PatientIntegrationConfiguration;
import com.alergoassist.patient.infrastructure.config.PatientIntegrationConfiguration.Outbox;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Component
class OutboxDispatcher {

    private enum Delivery {
        SUCCESS, NETWORK_FAILURE, HTTP_RETRYABLE, HTTP_REJECTED
    }

    private static final Logger LOG = LoggerFactory.getLogger(OutboxDispatcher.class);
    private static final int BATCH_SIZE = 10;
    private static final int[] RETRY_SECONDS = {30, 60, 300, 900};

    private final JpaOutboxRepository events;
    private final RestClient webhook;
    private final Outbox settings;
    private final URI destination;
    private final AtomicInteger pending = new AtomicInteger();
    private final Counter published;
    private final Counter failed;
    private final Counter retries;
    private final MeterRegistry metrics;

    OutboxDispatcher(JpaOutboxRepository events, Outbox settings,
            @Qualifier("webhookHttpRequests") HttpComponentsClientHttpRequestFactory requests, MeterRegistry metrics) {
        if (settings.pollIntervalMs() < 1 || settings.maxAttempts() < 1 || settings.maxAttempts() > 100) {
            throw new IllegalArgumentException("Outbox requires a positive poll interval and a maximum of 1 to 100 attempts.");
        }
        this.destination = settings.enabled() ? webhookDestination(settings) : null;
        this.settings = settings;
        this.events = events;
        this.webhook = RestClient.builder().requestFactory(requests).build();
        this.metrics = metrics;
        this.published = metrics.counter("patient.outbox.published");
        this.failed = metrics.counter("patient.outbox.failed");
        this.retries = metrics.counter("patient.outbox.retries");
        metrics.gauge("patient.outbox.pending", pending);
    }

    @Scheduled(fixedDelayString = "${patient.outbox.poll-interval-ms}",
            initialDelayString = "${patient.outbox.poll-interval-ms}")
    void poll() {
        try {
            if (settings.enabled()) {
                failed.increment(events.failExhausted(settings.maxAttempts()));
                for (int index = 0; index < BATCH_SIZE; index++) {
                    var claim = events.claim(settings.maxAttempts());
                    if (claim.isEmpty()) {
                        break;
                    }
                    deliver(claim.get());
                }
            }
            pending.set(events.pending());
        } catch (RuntimeException ignored) {
            LOG.error("Patient outbox poll failed");
        }
    }

    private void deliver(Claim claim) {
        // Claim and completion each commit separately. A crash after a successful POST may cause redelivery.
        Delivery outcome = post(claim.payload());
        OutboxStatus status = switch (outcome) {
            case SUCCESS -> OutboxStatus.PUBLISHED;
            case HTTP_REJECTED -> OutboxStatus.FAILED;
            default -> claim.attempts() < settings.maxAttempts() ? OutboxStatus.PENDING : OutboxStatus.FAILED;
        };
        int retry = status == OutboxStatus.PENDING ? RETRY_SECONDS[Math.min(claim.attempts(), RETRY_SECONDS.length) - 1] : 0;
        boolean completed = events.complete(claim, status, outcome == Delivery.SUCCESS ? null : outcome.name(), retry);
        if (completed) {
            switch (status) {
                case PUBLISHED -> published.increment();
                case FAILED -> failed.increment();
                case PENDING -> retries.increment();
            }
        }
        try (var ignored = MDC.putCloseable("correlation_id", correlation(claim.correlationId()))) {
            LOG.atInfo().addKeyValue("outcome", completed ? outcome.name() : "LEASE_LOST")
                    .log("Patient outbox delivery finished");
        }
    }

    private Delivery post(String payload) {
        Timer.Sample sample = Timer.start(metrics);
        Delivery result = Delivery.NETWORK_FAILURE;
        try {
            result = webhook.post().uri(destination).contentType(MediaType.APPLICATION_JSON)
                    .header("X-Patient-Webhook-Secret", settings.webhookSecret()).body(payload)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (response.getStatusCode().is2xxSuccessful()) {
                            return Delivery.SUCCESS;
                        }
                        return status == 408 || status == 429 || response.getStatusCode().is5xxServerError()
                                ? Delivery.HTTP_RETRYABLE : Delivery.HTTP_REJECTED;
                    });
            return result;
        } catch (ResourceAccessException ignored) {
            return result;
        } finally {
            sample.stop(metrics.timer("patient.outbox.delivery.duration", "outcome", result.name()));
        }
    }

    private static URI webhookDestination(Outbox settings) {
        String secret = settings.webhookSecret();
        if (secret == null || secret.isBlank() || secret.chars().anyMatch(character -> character <= 32 || character >= 127)) {
            throw new IllegalArgumentException("PATIENT_N8N_WEBHOOK_SECRET must be a non-empty visible ASCII secret.");
        }
        return PatientIntegrationConfiguration.trustedUri(settings.webhookUrl(), settings.allowLocalHttp(),
                "n8n", "PATIENT_N8N_WEBHOOK_URL");
    }

    private static String correlation(String value) {
        if (value != null && value.length() == 36) {
            try {
                return UUID.fromString(value).toString();
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }
}
