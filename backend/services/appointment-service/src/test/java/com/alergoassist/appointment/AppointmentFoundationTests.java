package com.alergoassist.appointment;

import com.alergoassist.appointment.infrastructure.config.AppointmentSettings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "appointment.schedule-zone=UTC")
class AppointmentFoundationTests {

    private static final OffsetDateTime START = OffsetDateTime.parse("2030-03-04T14:00:00Z");
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16")
            .withDatabaseName("appointment_test_db");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private AppointmentSettings settings;
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws Exception {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        Path key = Files.createTempFile("appointment-test-public-", ".pem");
        key.toFile().deleteOnExit();
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var publicKey = generator.generateKeyPair().getPublic();
        Files.writeString(key, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(publicKey.getEncoded()) + "\n-----END PUBLIC KEY-----\n");
        registry.add("appointment.security.public-key-path", key::toString);
    }

    @Test
    void migratesAllFoundationTablesAndIndexesAndStartsWithConfigurableScheduleZone() {
        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()
                """, String.class)).containsExactlyInAnyOrder("flyway_schema_history", "appointments",
                        "doctor_schedules", "doctor_schedule_windows", "doctor_schedule_exceptions",
                        "appointment_audit_events", "outbox_events", "idempotency_records");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname = current_schema()", String.class))
                .contains("appointment_doctor_no_overlap", "appointment_patient_no_overlap",
                        "appointments_doctor_start_idx", "appointments_patient_start_idx",
                        "doctor_schedule_exceptions_start_idx", "appointment_audit_history_idx",
                        "appointment_outbox_pending_idx", "idempotency_records_pkey");
        assertThat(settings.scheduleZone()).isEqualTo(ZoneId.of("UTC"));
    }

    @Test
    void enforcesFixedDurationAndIndependentDoctorAndPatientConflicts() {
        UUID patient = UUID.randomUUID();
        UUID doctor = UUID.randomUUID();
        UUID booked = insert(patient, doctor, START, START.plusMinutes(45));
        assertThat(jdbc.queryForObject("SELECT status FROM appointments WHERE id = ?", String.class, booked))
                .isEqualTo("SCHEDULED");
        assertConstraint("23P01", () ->
                insert(UUID.randomUUID(), doctor, START.plusMinutes(1), START.plusMinutes(46)));
        assertConstraint("23P01", () ->
                insert(patient, UUID.randomUUID(), START.plusMinutes(1), START.plusMinutes(46)));
        assertConstraint("23514", () ->
                insert(patient, doctor, START.plusHours(2), START.plusHours(1)));
        assertConstraint("23514", () ->
                insert(patient, doctor, START.plusHours(2), START.plusHours(3)));
        insert(patient, doctor, START.plusMinutes(45), START.plusMinutes(90));
        insert(UUID.randomUUID(), UUID.randomUUID(), START, START.plusMinutes(45));
    }

    @Test
    void allowsMultipleWeeklyWindowsAndScopesIdempotencyByActor() {
        UUID schedule = UUID.randomUUID();
        jdbc.update("INSERT INTO doctor_schedules (id, doctor_id) VALUES (?, ?)", schedule, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO doctor_schedule_windows (id, schedule_id, day_of_week, starts_at, ends_at)
                VALUES (?, ?, 1, TIME '08:00', TIME '10:00'), (?, ?, 1, TIME '14:00', TIME '16:00')
                """, UUID.randomUUID(), schedule, UUID.randomUUID(), schedule);
        String insert = """
                INSERT INTO idempotency_records (actor_id, idempotency_key, request_hash) VALUES (?, 'reserve', ?)
                """;
        UUID actor = UUID.randomUUID();
        jdbc.update(insert, actor, "a".repeat(64));
        assertConstraint("23505", () -> jdbc.update(insert, actor, "b".repeat(64)));
        jdbc.update(insert, UUID.randomUUID(), "a".repeat(64));
    }

    @Test
    void servesReadinessAndProtectsHttpRoutesWithCorrelatedProblems() throws Exception {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var readiness = get(http, "/actuator/health/readiness", UUID.randomUUID().toString());
            assertThat(readiness.statusCode()).isEqualTo(200);
            assertThat(json.readTree(readiness.body()).path("status").asString()).isEqualTo("UP");
            UUID correlation = UUID.randomUUID();
            var denied = get(http, "/api/v1/appointments", correlation.toString());
            assertThat(denied.statusCode()).isEqualTo(401);
            assertThat(denied.headers().firstValue("Content-Type")).hasValueSatisfying(
                    value -> assertThat(value).startsWith("application/problem+json"));
            assertThat(denied.headers().firstValue("X-Correlation-ID")).contains(correlation.toString());
            assertThat(json.readTree(denied.body()).path("correlationId").asString()).isEqualTo(correlation.toString());
            assertThat(get(http, "/v3/api-docs", "invalid").statusCode()).isEqualTo(401);
        }
    }

    private HttpResponse<String> get(HttpClient client, String path, String correlation)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("X-Correlation-ID", correlation).timeout(Duration.ofSeconds(10)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private UUID insert(UUID patient, UUID doctor, OffsetDateTime starts, OffsetDateTime ends) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO appointments (id, patient_id, doctor_id, assignment_id, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, patient, doctor, UUID.randomUUID(), starts, ends);
        return id;
    }

    private void assertConstraint(String sqlState, Runnable insert) {
        assertThatThrownBy(insert::run).rootCause().isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo(sqlState));
    }
}
