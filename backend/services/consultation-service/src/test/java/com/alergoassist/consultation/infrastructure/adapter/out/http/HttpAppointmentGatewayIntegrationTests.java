package com.alergoassist.consultation.infrastructure.adapter.out.http;

import com.alergoassist.consultation.application.Actor;
import com.alergoassist.consultation.domain.ConsultationFailure;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

class HttpAppointmentGatewayIntegrationTests {
    private HttpServer server;
    private AtomicReference<String> method;
    private AtomicReference<String> authorization;
    private AtomicReference<String> correlation;

    @BeforeEach
    void startDependencyStub() throws Exception {
        method = new AtomicReference<>(); authorization = new AtomicReference<>(); correlation = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            method.set(exchange.getRequestMethod()); authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            correlation.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopDependencyStub() { server.stop(0); }

    @Test
    void reportsCreateDependencyFailureAndPropagatesSecurityHeaders() {
        var actor = actor(); var gateway = gateway();
        assertThatThrownBy(() -> gateway.get(UUID.randomUUID(), actor))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.DEPENDENCY);
        assertThat(method.get()).isEqualTo("GET");
        assertThat(authorization.get()).isEqualTo("Bearer synthetic-token");
        assertThat(correlation.get()).isEqualTo(actor.correlationId().toString());
    }

    @Test
    void reportsCompleteDependencyFailureForStatusPatch() {
        var gateway = gateway();
        assertThatThrownBy(() -> gateway.changeStatus(UUID.randomUUID(), "COMPLETED", 3, actor()))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.DEPENDENCY);
        assertThat(method.get()).isEqualTo("PATCH");
    }

    private HttpAppointmentGateway gateway() {
        return new HttpAppointmentGateway(new ObjectMapper(), "http://127.0.0.1:" + server.getAddress().getPort(), true, Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    private static Actor actor() { return new Actor(UUID.randomUUID(), Set.of("DOCTOR"), "synthetic-token", UUID.randomUUID()); }
}
