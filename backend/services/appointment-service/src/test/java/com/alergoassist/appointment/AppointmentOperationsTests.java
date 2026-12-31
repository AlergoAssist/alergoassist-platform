package com.alergoassist.appointment;

import com.alergoassist.appointment.domain.Appointment;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAdjusters;
import java.time.DayOfWeek;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "appointment.security.allowed-origins=https://clinic.example.test")
class AppointmentOperationsTests {

    private static final String PATH = "/api/v1/appointments";
    private static final LocalDate DATE = LocalDate.now().plusMonths(1).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    private static final KeyPair KEYS = keyPair();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID ASSISTANT = UUID.randomUUID();
    private static final Map<UUID, Context> PATIENTS = new ConcurrentHashMap<>();
    private static final Set<UUID> ACTIVE_DOCTORS = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> UNAVAILABLE_PATIENTS = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> INVALID_RESPONSES = ConcurrentHashMap.newKeySet();
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static final ObjectMapper FIXTURE_JSON = new ObjectMapper();
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16")
            .withDatabaseName("appointment_operations_test");
    private static HttpServer providers;
    private static java.nio.file.Path publicKey;

    record Context(UUID doctor, UUID assignment, boolean active, Set<UUID> priorDoctors) {}
    record Response(int status, JsonNode body) {}
    record Fixture(UUID patient, UUID doctor, UUID assignment) {}

    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws Exception {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        publicKey = Files.createTempFile("appointment-operations-public-", ".pem");
        Files.writeString(publicKey, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n");
        registry.add("appointment.security.public-key-path", publicKey::toString);
        providers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        providers.createContext("/internal/v1/appointments/", AppointmentOperationsTests::provider);
        providers.start();
        String origin = "http://127.0.0.1:" + providers.getAddress().getPort();
        registry.add("appointment.dependencies.identity-origin", () -> origin);
        registry.add("appointment.dependencies.patient-origin", () -> origin);
        registry.add("appointment.dependencies.allow-local-http", () -> true);
    }

    @AfterAll
    static void cleanup() throws Exception {
        CLIENT.close();
        if (providers != null) {
            providers.stop(0);
        }
        if (publicKey != null) {
            Files.deleteIfExists(publicKey);
        }
    }

    @Test
    void enforcesExplicitCorsForAppointmentPreflight() throws Exception {
        var allowed = cors("https://clinic.example.test");
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Origin"))
                .contains("https://clinic.example.test");
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Headers").orElseThrow().toLowerCase())
                .contains("authorization", "content-type", "idempotency-key");
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();

        var rejected = cors("https://elsewhere.example.test");
        assertThat(rejected.statusCode()).isEqualTo(403);
    }

    @Test
    void reservesFromCurrentAssignmentAndRecordsAtomicAuditOutboxAndImmutableReplay() throws Exception {
        var booked = fixture();
        var first = reserve(booked.patient(), at("08:00"), "res-1");
        assertThat(first.status()).isEqualTo(201);
        UUID id = id(first.body());
        assertThat(first.body().path("doctorId").asString()).isEqualTo(booked.doctor().toString());
        assertThat(first.body().path("assignmentId").asString()).isEqualTo(booked.assignment().toString());
        assertThat(first.body().path("status").asString()).isEqualTo("SCHEDULED");
        assertThat(Duration.between(OffsetDateTime.parse(first.body().path("startAt").asString()),
                OffsetDateTime.parse(first.body().path("endAt").asString()))).isEqualTo(Appointment.DURATION);
        assertThat(request("PATCH", PATH + "/" + id + "/status", ASSISTANT, "ASSISTANT",
                Map.of("status", "CONFIRMED", "version", 0), null).status()).isEqualTo(200);
        assertThat(reserve(booked.patient(), at("08:00"), "res-1").body()).isEqualTo(first.body());
        assertThat(reserve(booked.patient(), at("08:45"), "res-1").status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointment_audit_events WHERE appointment_id = ?", Integer.class, id))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT event_type FROM outbox_events WHERE appointment_id = ? AND published_at IS NULL AND transport = 'KAFKA'
                ORDER BY occurred_at
                """, String.class, id)).containsExactly("AppointmentCreated", "AppointmentStatusChanged");
        assertThat(jdbc.queryForObject("""
                SELECT previous_value->>'status' FROM appointment_audit_events
                WHERE appointment_id = ? AND event_type = 'CONFIRMED'
                """, String.class, id)).isEqualTo("SCHEDULED");
    }

    @Test
    void enforcesEligibilitySlotValidationAndRoleScope() throws Exception {
        var fixture = fixture();
        UUID unassigned = UUID.randomUUID();
        UUID inactive = UUID.randomUUID();
        PATIENTS.put(inactive, new Context(fixture.doctor(), fixture.assignment(), false, Set.of()));
        assertThat(reserve(unassigned, at("08:00"), "unassigned").status()).isEqualTo(422);
        assertThat(reserve(inactive, at("08:00"), "inactive").status()).isEqualTo(422);
        assertThat(reserve(fixture.patient(), at("08:15"), "off-grid").status()).isEqualTo(422);
        assertThat(request("POST", PATH, ASSISTANT, "ASSISTANT", Map.of("patientId", fixture.patient(), "startAt",
                at("08:00"), "durationMinutes", 30), "wrong-duration").status()).isEqualTo(400);
        assertThat(request("POST", PATH, UUID.randomUUID(), "DOCTOR", reservation(fixture.patient(), at("08:00")),
                "other").status()).isEqualTo(422);
        assertThat(request("POST", PATH, UUID.randomUUID(), "NURSE", reservation(fixture.patient(), at("08:00")),
                "nurse").status()).isEqualTo(403);
        ACTIVE_DOCTORS.remove(fixture.doctor());
        assertThat(reserve(fixture.patient(), at("08:00"), "inactive-doctor").status()).isEqualTo(422);
        UNAVAILABLE_PATIENTS.add(fixture.patient());
        assertThat(reserve(fixture.patient(), at("08:00"), "unavailable-patient").status()).isEqualTo(503);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE patient_id = ?",
                Integer.class, fixture.patient())).isZero();
    }

    @Test
    void validatesScheduleExceptionsAvailabilityAndCancellation() throws Exception {
        var fixture = fixture();
        String schedule = PATH + "/schedules/" + fixture.doctor();
        assertThat(request("GET", schedule, fixture.doctor(), "DOCTOR", null, null).status()).isEqualTo(200);
        assertThat(request("GET", schedule, UUID.randomUUID(), "DOCTOR", null, null).status()).isEqualTo(403);
        assertThat(request("PUT", schedule, ASSISTANT, "ASSISTANT", windows("08:00", "10:00"), null).status()).isEqualTo(403);
        var exception = request("POST", schedule + "/exceptions", ADMIN, "ADMIN",
                Map.of("date", DATE.toString(), "startAt", "08:45", "endAt", "09:00", "reasonCode", "LEAVE"), null);
        assertThat(exception.status()).isEqualTo(201);
        assertThat(reserve(fixture.patient(), at("08:45"), "exception").status()).isEqualTo(422);
        var target = reserve(fixture.patient(), at("08:00"), "slot");
        assertThat(target.status()).isEqualTo(201);
        UUID id = id(target.body());
        assertThat(request("PUT", schedule, ADMIN, "ADMIN", windows("09:00", "12:00"), null).status()).isEqualTo(409);
        assertThat(request("POST", schedule + "/exceptions", ADMIN, "ADMIN",
                Map.of("date", DATE.toString(), "reasonCode", "VACATION"), null).status()).isEqualTo(409);
        var availability = request("GET", PATH + "/availability?patientId=" + fixture.patient() + "&date=" + DATE,
                ASSISTANT, "ASSISTANT", null, null);
        assertThat(availability.body().path("timezone").asString()).isEqualTo("America/Guayaquil");
        assertThat(availability.body().path("availableSlots").size()).isEqualTo(3);
        assertThat(request("PATCH", PATH + "/" + id + "/status", ASSISTANT, "ASSISTANT",
                Map.of("status", "CANCELLED", "reasonCode", "PATIENT_REQUEST", "version", 0), null).status()).isEqualTo(200);
        assertThat(reserve(fixture.patient(), at("08:00"), "new-slot").status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT cancelled_by FROM appointments WHERE id = ?", UUID.class, id)).isEqualTo(ASSISTANT);
        assertThat(jdbc.queryForObject("SELECT event_type FROM outbox_events WHERE appointment_id = ? AND event_type = 'AppointmentCancelled'",
                String.class, id)).isEqualTo("AppointmentCancelled");
        assertThat(request("DELETE", schedule + "/exceptions/" + id(exception.body()), ADMIN, "ADMIN", null, null).status())
                .isEqualTo(204);
    }

    @Test
    void failsClosedOnInvalidDependencyResponseAndRollsBackWhenOutboxInsertionFails() throws Exception {
        var invalid = fixture();
        INVALID_RESPONSES.add(invalid.patient());
        assertThat(reserve(invalid.patient(), at("08:00"), "invalid-context").status()).isEqualTo(502);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE patient_id = ?", Integer.class,
                invalid.patient())).isZero();

        assertThat(request("GET", PATH + "/patients?search=invalid-page", ASSISTANT, "ASSISTANT", null, null)
                .status()).isEqualTo(502);

        var failed = fixture();
        jdbc.execute("""
                ALTER TABLE outbox_events ADD CONSTRAINT reject_test_outbox
                CHECK (payload->>'patientId' <> '%s')
                """.formatted(failed.patient()));
        try {
            assertThat(reserve(failed.patient(), at("08:00"), "rollback").status()).isEqualTo(500);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE patient_id = ?", Integer.class,
                    failed.patient())).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM idempotency_records WHERE actor_id = ? AND idempotency_key = 'rollback'
                    """, Integer.class, ASSISTANT)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_test_outbox");
        }
        assertThat(reserve(failed.patient(), at("08:00"), "rollback").status()).isEqualTo(201);
    }

    @Test
    void reprogramsWithOriginalDoctorAfterReassignmentAndRejectsConflictAndStaleVersion() throws Exception {
        var before = fixture();
        var original = reserve(before.patient(), at("08:00"), "original");
        assertThat(original.status()).isEqualTo(201);
        UUID id = id(original.body());
        var replacement = fixture();
        PATIENTS.put(before.patient(), new Context(replacement.doctor(), replacement.assignment(), true, Set.of(before.doctor())));
        var changed = request("PUT", PATH + "/" + id, before.doctor(), "DOCTOR",
                Map.of("startAt", at("08:45"), "version", 0), null);
        assertThat(changed.status()).isEqualTo(200);
        assertThat(changed.body().path("doctorId").asString()).isEqualTo(before.doctor().toString());
        assertThat(changed.body().path("assignmentId").asString()).isEqualTo(before.assignment().toString());
        var slots = request("GET", PATH + "/" + id + "/availability?date=" + DATE,
                before.doctor(), "DOCTOR", null, null);
        assertThat(slots.status()).isEqualTo(200);
        assertThat(slots.body().path("doctorId").asString()).isEqualTo(before.doctor().toString());
        var timeline = request("GET", PATH + "/" + id + "/history", before.doctor(), "DOCTOR", null, null);
        assertThat(timeline.status()).isEqualTo(200);
        assertThat(timeline.body().get(0).path("eventType").asString()).isEqualTo("RESCHEDULED");
        var name = request("GET", PATH + "/" + id + "/patient", before.doctor(), "DOCTOR", null, null);
        assertThat(name.status()).isEqualTo(200);
        assertThat(name.body().propertyNames()).containsExactlyInAnyOrder("patientId", "firstName", "lastName");
        assertThat(reserve(before.patient(), at("09:30"), "new-doctor").body().path("doctorId").asString())
                .isEqualTo(replacement.doctor().toString());
        assertThat(request("PUT", PATH + "/" + id, ADMIN, "ADMIN",
                Map.of("startAt", at("09:30"), "version", 1), null).status()).isEqualTo(409);
        assertThat(request("PUT", PATH + "/" + id, ADMIN, "ADMIN",
                Map.of("startAt", at("08:00"), "version", 0), null).status()).isEqualTo(409);
        assertThat(request("GET", PATH + "/" + id, replacement.doctor(), "DOCTOR", null, null).status()).isEqualTo(404);
        assertThat(request("GET", PATH + "/" + id + "/history", replacement.doctor(), "DOCTOR", null, null).status())
                .isEqualTo(404);
        assertThat(request("GET", PATH + "/patients?search=Test%20Patient", before.doctor(), "DOCTOR", null, null).status())
                .isEqualTo(200);
        var page = request("GET", PATH + "?patientId=" + before.patient() + "&size=1&sort=startAt,desc",
                before.doctor(), "DOCTOR", null, null);
        assertThat(page.body().path("totalElements").asInt()).isEqualTo(1);
    }

    @Test
    void concurrentRequestsLeaveOneOverlapWinnerAndOneIdempotentResult() throws Exception {
        var fixture = fixture();
        UUID other = UUID.randomUUID();
        PATIENTS.put(other, new Context(fixture.doctor(), UUID.randomUUID(), true, Set.of()));
        var keyA = UUID.randomUUID().toString();
        var keyB = UUID.randomUUID().toString();
        var racing = race(() -> reserve(fixture.patient(), at("08:00"), keyA), () -> reserve(other, at("08:00"), keyB));
        assertThat(racing.stream().map(Response::status).toList()).containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE doctor_id = ?", Integer.class, fixture.doctor()))
                .isEqualTo(1);
        var same = race(() -> reserve(fixture.patient(), at("08:45"), "same"), () -> reserve(fixture.patient(), at("08:45"), "same"));
        assertThat(same.stream().map(Response::status).toList()).containsExactly(201, 201);
        assertThat(same.get(0).body()).isEqualTo(same.get(1).body());
        UUID created = id(same.getFirst().body());
        assertThat(jdbc.queryForList("SELECT transport FROM outbox_events WHERE appointment_id = ?", String.class, created))
                .containsExactlyInAnyOrder("KAFKA", "RABBITMQ");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointment_audit_events WHERE appointment_id = ?", Integer.class, created))
                .isEqualTo(1);
    }

    @Test
    void postgresArbitratesConcurrentDoctorAndPatientConflictsWithoutPrechecks() throws Exception {
        UUID doctor = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        var start = OffsetDateTime.parse(at("11:00"));
        assertThat(exclusionWhileFirstInsertIsUncommitted(start, doctor, UUID.randomUUID(), doctor, UUID.randomUUID()))
                .isEqualTo("23P01");
        assertThat(exclusionWhileFirstInsertIsUncommitted(start, UUID.randomUUID(), patient, UUID.randomUUID(), patient))
                .isEqualTo("23P01");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE doctor_id = ?", Integer.class, doctor))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE patient_id = ?", Integer.class, patient))
                .isEqualTo(1);
    }

    private String exclusionWhileFirstInsertIsUncommitted(OffsetDateTime start, UUID firstDoctor, UUID firstPatient,
                                                           UUID secondDoctor, UUID secondPatient) throws Exception {
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var contender = new TransactionTemplate(transactions).execute(transaction -> {
                int owner = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                assertThat(insert(start, firstDoctor, firstPatient)).isEqualTo("committed");
                var second = worker.submit(() -> insert(start, secondDoctor, secondPatient));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                boolean blocked = false;
                while (!second.isDone() && System.nanoTime() < deadline) {
                    blocked = Boolean.TRUE.equals(jdbc.queryForObject("""
                            SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))
                            """, Boolean.class, owner));
                    if (blocked) {
                        break;
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                assertThat(blocked).as("Second insert waited on the first PostgreSQL transaction").isTrue();
                return second;
            });
            return contender.get(10, TimeUnit.SECONDS);
        }
    }

    private String insert(OffsetDateTime start, UUID doctor, UUID patient) {
        try {
            jdbc.update("""
                    INSERT INTO appointments (id, patient_id, doctor_id, assignment_id, starts_at, ends_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), patient, doctor, UUID.randomUUID(), start, start.plusMinutes(45));
            return "committed";
        } catch (DataIntegrityViolationException failure) {
            return ((java.sql.SQLException) failure.getMostSpecificCause()).getSQLState();
        }
    }

    private <T> List<T> race(java.util.concurrent.Callable<T> first, java.util.concurrent.Callable<T> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return first.call(); });
            var b = workers.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
    }

    private Fixture fixture() throws Exception {
        var result = new Fixture(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        ACTIVE_DOCTORS.add(result.doctor());
        PATIENTS.put(result.patient(), new Context(result.doctor(), result.assignment(), true, Set.of()));
        assertThat(request("PUT", PATH + "/schedules/" + result.doctor(), ADMIN, "ADMIN",
                windows("08:00", "12:00"), null).status()).isEqualTo(200);
        return result;
    }

    private Map<String, Object> windows(String start, String end) {
        return Map.of("windows", List.of(Map.of("day", DATE.getDayOfWeek().name(), "startAt", start, "endAt", end)));
    }

    private Response reserve(UUID patient, String start, String key) throws Exception {
        return request("POST", PATH, ASSISTANT, "ASSISTANT", reservation(patient, start), key);
    }

    private Map<String, Object> reservation(UUID patient, String start) {
        return Map.of("patientId", patient, "startAt", start);
    }

    private HttpResponse<String> cors(String origin) throws Exception {
        var preflight = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).header("Origin", origin)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key")
                .build();
        return CLIENT.send(preflight, HttpResponse.BodyHandlers.ofString());
    }

    private Response request(String method, String path, UUID actor, String role, Object data, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + token(actor, role));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        var response = CLIENT.send(request.header("Content-Type", "application/json")
                .method(method, data == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(),
                HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body().isBlank() ? null : json.readTree(response.body()));
    }

    private static String token(UUID actor, String role) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().subject(actor.toString()).issuer("urn:alergoassist:identity")
                .audience("alergoassist-api").issueTime(Date.from(now.minusSeconds(1))).expirationTime(Date.from(now.plusSeconds(360)))
                .jwtID(UUID.randomUUID().toString()).claim("sid", UUID.randomUUID().toString()).claim("token_use", "access")
                .claim("roles", List.of(role)).claim("permissions", List.of("PATIENT_APPOINTMENT_CONTEXT", "APPOINTMENT_DOCTOR_VERIFY"))
                .build();
        var signed = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        signed.sign(new RSASSASigner(KEYS.getPrivate()));
        return signed.serialize();
    }

    private static void provider(HttpExchange request) throws java.io.IOException {
        try (request) {
            var path = request.getRequestURI().getPath().split("/");
            var bearer = request.getRequestHeaders().getFirst("Authorization");
            if (bearer == null || request.getRequestHeaders().getFirst("X-Correlation-ID") == null) {
                request.sendResponseHeaders(401, -1);
                return;
            }
            var claims = SignedJWT.parse(bearer.substring(7)).getJWTClaimsSet();
            boolean doctor = claims.getStringListClaim("roles").contains("DOCTOR");
            UUID caller = UUID.fromString(claims.getSubject());
            if (path.length == 5) {
                if (request.getRequestURI().getRawQuery().contains("search=invalid-page")) {
                    send(request, Map.of("content", List.of(), "page", 0, "size", 20,
                            "totalElements", 1, "totalPages", 0));
                } else {
                    send(request, Map.of("content", List.of(), "page", 0, "size", 20,
                            "totalElements", 0, "totalPages", 0));
                }
                return;
            }
            UUID subject = UUID.fromString(path[5]);
            if (path[4].equals("doctors")) {
                if (doctor && !caller.equals(subject)) {
                    request.sendResponseHeaders(403, -1);
                } else if (ACTIVE_DOCTORS.contains(subject)) {
                    send(request, Map.of("id", subject, "status", "ACTIVE", "roles", List.of("DOCTOR"),
                            "firstName", "Synthetic", "lastName", "Doctor"));
                } else {
                    request.sendResponseHeaders(404, -1);
                }
                return;
            }
            if (UNAVAILABLE_PATIENTS.contains(subject)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            if (INVALID_RESPONSES.contains(subject)) {
                send(request, Map.of("patientId", subject, "patientStatus", "ACTIVE", "doctorId", "invalid"));
                return;
            }
            Context context = PATIENTS.get(subject);
            boolean historical = path.length == 7;
            if (context == null || !context.active()
                    || (doctor && !caller.equals(context.doctor()) && !(historical && context.priorDoctors().contains(caller)))) {
                request.sendResponseHeaders(404, -1);
            } else if (historical && path[6].equals("display-name")) {
                send(request, Map.of("patientId", subject, "firstName", "Synthetic", "lastName", "Patient"));
            } else if (historical) {
                request.sendResponseHeaders(204, -1);
            } else {
                send(request, Map.of("patientId", subject, "doctorId", context.doctor(), "assignmentId", context.assignment(),
                        "patientStatus", "ACTIVE"));
            }
        } catch (java.text.ParseException failure) {
            throw new java.io.IOException(failure);
        }
    }

    private static void send(HttpExchange request, Map<String, Object> payload) throws java.io.IOException {
        byte[] bytes = FIXTURE_JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        request.getResponseHeaders().set("Content-Type", "application/json");
        request.sendResponseHeaders(200, bytes.length);
        request.getResponseBody().write(bytes);
    }

    private static KeyPair keyPair() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static UUID id(JsonNode json) {
        return UUID.fromString(json.path("id").asString());
    }

    private static String at(String time) {
        return DATE + "T" + time + ":00-05:00";
    }
}
