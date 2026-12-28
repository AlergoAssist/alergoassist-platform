package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.PatientHttpStub;
import com.alergoassist.patient.PatientTestConfiguration;
import com.alergoassist.patient.application.port.out.OutboxPort.PatientAssigned;
import com.alergoassist.patient.infrastructure.config.PatientIntegrationConfiguration.Outbox;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "patient.outbox.poll-interval-ms=3600000")
@ActiveProfiles("test")
@Import(PatientTestConfiguration.class)
class OutboxDispatcherTests {

    private static final String TEST_SECRET = "fixture-webhook-secret";
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @Autowired private JpaOutboxRepository outbox;
    @Autowired private OutboxDispatcher disabled;
    @Autowired private PatientHttpStub stub;
    @Autowired private TransactionTemplate transaction;
    @Autowired private JdbcTemplate jdbc;
    @Autowired @Qualifier("webhookHttpRequests") private HttpComponentsClientHttpRequestFactory requests;

    @AfterEach
    void closeMetrics() {
        metrics.close();
    }

    @Test
    void sendsCommittedClaimsWithDedicatedSecretAndPublishesOnSuccess() throws Exception {
        UUID event = pendingEvent();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        stub.webhookReplies.add(new PatientHttpStub.Reply(204, "", null, entered, release));
        var dispatcher = dispatcher(5, metrics);
        var poll = CompletableFuture.runAsync(dispatcher::poll);
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(attempts(event)).isEqualTo(1);
            assertThat(outbox.claim(5)).isEmpty();
        } finally {
            release.countDown();
        }
        poll.get(10, TimeUnit.SECONDS);
        var call = stub.webhookCalls.stream().filter(request -> request.body().contains(event.toString())).findFirst()
                .orElseThrow();
        assertThat(TEST_SECRET.equals(call.secret())).as("Webhook receives the dedicated secret").isTrue();
        assertThat(call.token() == null && call.cookie() == null).as("Webhook delivery omits bearer credentials and cookies")
                .isTrue();
        assertThat(call.body().contains("PatientAssigned")).as("Webhook receives an assignment event").isTrue();
        assertThat(status(event)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM outbox_events WHERE id = ?", Boolean.class, event))
                .isTrue();
        assertThat(metrics.counter("patient.outbox.published").count()).isEqualTo(1);
        assertThat(metrics.timer("patient.outbox.delivery.duration", "outcome", "SUCCESS").count()).isEqualTo(1);
    }

    @Test
    void schedulesAllFourBackoffsAndStopsAfterTheFifthDeliveryAttempt() {
        UUID event = pendingEvent();
        int[] delays = {30, 60, 300, 900};
        var dispatcher = dispatcher(5, metrics);
        for (int index = 0; index < delays.length; index++) {
            stub.webhookReplies.add(new PatientHttpStub.Reply(index == 0 ? 429 : 503, "Fixture error body"));
            dispatcher.poll();
            assertThat(status(event)).isEqualTo("PENDING");
            assertThat(attempts(event)).isEqualTo(index + 1);
            Double seconds = jdbc.queryForObject("""
                    SELECT extract(epoch FROM next_attempt_at - statement_timestamp()) FROM outbox_events WHERE id = ?
                    """, Double.class, event);
            assertThat(seconds).isBetween(delays[index] - 5.0, delays[index] + 1.0);
            makeDue(event);
        }
        stub.webhookReplies.add(new PatientHttpStub.Reply(500, "Never persist this fixture error"));
        dispatcher.poll();
        dispatcher.poll();
        assertThat(status(event)).isEqualTo("FAILED");
        assertThat(attempts(event)).isEqualTo(5);
        assertThat(error(event)).isEqualTo("HTTP_RETRYABLE");
        assertThat(metrics.counter("patient.outbox.retries").count()).isEqualTo(4);
        assertThat(metrics.counter("patient.outbox.failed").count()).isEqualTo(1);
    }

    @Test
    void neverFollowsWebhookRedirectsAndFailsPermanentRejectionsImmediately() {
        UUID event = pendingEvent();
        int calls = stub.webhookCalls.size();
        stub.webhookReplies.add(new PatientHttpStub.Reply(302, "", stub.origin() + "/redirected", null, null));
        dispatcher(5, metrics).poll();
        assertThat(status(event)).isEqualTo("FAILED");
        assertThat(attempts(event)).isEqualTo(1);
        assertThat(error(event)).isEqualTo("HTTP_REJECTED");
        assertThat(stub.webhookCalls.size()).isEqualTo(calls + 1);
    }

    @Test
    void retriesTransportTimeoutsWithoutRecordingUpstreamPayloads() {
        UUID event = pendingEvent();
        var release = new CountDownLatch(1);
        stub.webhookReplies.add(new PatientHttpStub.Reply(204, "", null, null, release));
        var dispatcher = dispatcher(2, metrics);
        try {
            dispatcher.poll();
            assertThat(status(event)).isEqualTo("PENDING");
            assertThat(error(event)).isEqualTo("NETWORK_FAILURE");
        } finally {
            release.countDown();
        }
        makeDue(event);
        dispatcher.poll();
        assertThat(status(event)).isEqualTo("PUBLISHED");
        assertThat(attempts(event)).isEqualTo(2);
    }

    @Test
    void recoversExpiredLeasesAndRejectsCompletionFromAnOldOwner() throws Exception {
        UUID event = pendingEvent();
        var first = CompletableFuture.supplyAsync(() -> outbox.claim(5));
        var second = CompletableFuture.supplyAsync(() -> outbox.claim(5));
        CompletableFuture.allOf(first, second).get(10, TimeUnit.SECONDS);
        var claims = List.of(first.join(), second.join()).stream().flatMap(java.util.Optional::stream).toList();
        assertThat(claims).hasSize(1);
        var old = claims.getFirst();
        expire(event);
        assertThat(outbox.complete(old, OutboxStatus.PUBLISHED, null, 0)).isFalse();
        var recovered = outbox.claim(5).orElseThrow();
        assertThat(recovered.owner()).isNotEqualTo(old.owner());
        assertThat(recovered.attempts()).isEqualTo(2);
        assertThat(outbox.complete(old, OutboxStatus.FAILED, "HTTP_REJECTED", 0)).isFalse();
        assertThat(outbox.complete(recovered, OutboxStatus.PUBLISHED, null, 0)).isTrue();
        assertThat(status(event)).isEqualTo("PUBLISHED");
    }

    @Test
    void repeatedCrashRecoveryCannotExceedTheAttemptLimit() {
        UUID event = pendingEvent();
        for (int attempt = 1; attempt <= 2; attempt++) {
            assertThat(outbox.claim(2).orElseThrow().attempts()).isEqualTo(attempt);
            expire(event);
        }
        assertThat(outbox.claim(2)).isEmpty();
        int calls = stub.webhookCalls.size();
        dispatcher(2, metrics).poll();
        assertThat(status(event)).isEqualTo("FAILED");
        assertThat(attempts(event)).isEqualTo(2);
        assertThat(error(event)).isEqualTo("ATTEMPTS_EXHAUSTED");
        assertThat(stub.webhookCalls.size()).isEqualTo(calls);
    }

    @Test
    void disabledDispatcherLeavesPendingEventsUnclaimedAndDoesNotCallWebhook() {
        UUID event = pendingEvent();
        int calls = stub.webhookCalls.size();
        disabled.poll();
        assertThat(status(event)).isEqualTo("PENDING");
        assertThat(attempts(event)).isZero();
        assertThat(stub.webhookCalls.size()).isEqualTo(calls);
        var claim = outbox.claim(5).orElseThrow();
        assertThat(outbox.complete(claim, OutboxStatus.PUBLISHED, null, 0)).isTrue();
    }

    @Test
    void rejectsMissingSecretsAndUntrustedHttpWhenEnabled() {
        assertThatThrownBy(() -> new OutboxDispatcher(outbox,
                new Outbox(true, 1000, 5, stub.origin() + "/webhook", "", true), requests, metrics))
                .hasMessageContaining("PATIENT_N8N_WEBHOOK_SECRET");
        assertThatThrownBy(() -> new OutboxDispatcher(outbox,
                new Outbox(true, 1000, 5, "http://external.example.test/webhook", TEST_SECRET, true),
                requests, metrics)).hasMessageContaining("PATIENT_N8N_WEBHOOK_URL");
    }

    private OutboxDispatcher dispatcher(int limit, SimpleMeterRegistry metrics) {
        Outbox settings = new Outbox(true, 1000, limit, stub.origin() + "/webhook", TEST_SECRET, true);
        return new OutboxDispatcher(outbox, settings, requests, metrics);
    }

    private UUID pendingEvent() {
        UUID id = UUID.randomUUID();
        Instant occurredAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MICROS);
        transaction.executeWithoutResult(status -> outbox.append(new PatientAssigned(id, occurredAt, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID())));
        return id;
    }

    private String status(UUID event) {
        return jdbc.queryForObject("SELECT status FROM outbox_events WHERE id = ?", String.class, event);
    }

    private String error(UUID event) {
        return jdbc.queryForObject("SELECT last_error FROM outbox_events WHERE id = ?", String.class, event);
    }

    private Integer attempts(UUID event) {
        return jdbc.queryForObject("SELECT attempts FROM outbox_events WHERE id = ?", Integer.class, event);
    }

    private void expire(UUID event) {
        jdbc.update("UPDATE outbox_events SET locked_until = statement_timestamp() - INTERVAL '1 second' WHERE id = ?", event);
    }

    private void makeDue(UUID event) {
        jdbc.update("UPDATE outbox_events SET next_attempt_at = statement_timestamp() - INTERVAL '1 second' WHERE id = ?", event);
    }
}
