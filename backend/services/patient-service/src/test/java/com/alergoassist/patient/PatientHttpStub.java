package com.alergoassist.patient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class PatientHttpStub implements AutoCloseable {

    public record Reply(int status, String body, String redirect, CountDownLatch entered, CountDownLatch release,
            boolean stream) {
        public Reply(int status, String body, String redirect, CountDownLatch entered, CountDownLatch release) {
            this(status, body, redirect, entered, release, false);
        }

        public Reply(int status, String body) {
            this(status, body, null, null, null);
        }
    }

    public record Call(String path, String token, String correlation, String secret, String body, String cookie) {
    }

    public final ConcurrentHashMap<UUID, Reply> identityReplies = new ConcurrentHashMap<>();
    public final ConcurrentLinkedQueue<Call> identityCalls = new ConcurrentLinkedQueue<>();
    public final ConcurrentLinkedQueue<Call> webhookCalls = new ConcurrentLinkedQueue<>();
    public final ConcurrentLinkedQueue<Reply> webhookReplies = new ConcurrentLinkedQueue<>();

    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor = Executors.newFixedThreadPool(6);

    PatientHttpStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/internal/v1/users/", this::identity);
        server.createContext("/webhook", this::webhook);
        server.createContext("/redirected", exchange -> {
            webhookCalls.add(call(exchange));
            send(exchange, new Reply(204, ""));
        });
        server.start();
    }

    public String origin() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public static String verification(UUID id, String status, String roles) {
        return """
                {"id":"%s","status":"%s","roles":%s}
                """.formatted(id, status, roles);
    }

    private void identity(HttpExchange exchange) throws IOException {
        try (exchange) {
            UUID doctor = UUID.fromString(exchange.getRequestURI().getPath().split("/")[4]);
            identityCalls.add(call(exchange));
            Reply reply = identityReplies.getOrDefault(doctor, new Reply(200, verification(doctor, "ACTIVE", "[\"DOCTOR\"]")));
            send(exchange, reply);
        }
    }

    private void webhook(HttpExchange exchange) throws IOException {
        try (exchange) {
            webhookCalls.add(call(exchange));
            Reply reply = webhookReplies.poll();
            send(exchange, reply == null ? new Reply(204, "") : reply);
        }
    }

    private Call call(HttpExchange exchange) throws IOException {
        var headers = exchange.getRequestHeaders();
        return new Call(exchange.getRequestURI().getPath(), headers.getFirst("Authorization"),
                headers.getFirst("X-Correlation-ID"), headers.getFirst("X-Patient-Webhook-Secret"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), headers.getFirst("Cookie"));
    }

    private void send(HttpExchange exchange, Reply reply) throws IOException {
        if (reply.stream()) {
            stream(exchange, reply);
            return;
        }
        if (reply.entered() != null) {
            reply.entered().countDown();
        }
        if (reply.release() != null) {
            try {
                reply.release().await(8, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (reply.redirect() != null) {
            exchange.getResponseHeaders().set("Location", reply.redirect());
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(reply.status(), -1);
        } else {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void stream(HttpExchange exchange, Reply reply) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.status(), 0);
        var output = exchange.getResponseBody();
        output.write(reply.body().getBytes(StandardCharsets.UTF_8));
        output.flush();
        try {
            // Keep the body open without letting the socket read timeout account for the return.
            for (int index = 0; index < 80 && !reply.release().await(100, TimeUnit.MILLISECONDS); index++) {
                output.write(' ');
                output.flush();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
