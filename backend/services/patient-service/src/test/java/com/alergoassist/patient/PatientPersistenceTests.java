package com.alergoassist.patient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "springdoc.api-docs.enabled=true", "patient.security.allowed-origins=https://clinic.example.test"
})
@ActiveProfiles("test")
@Import(PatientTestConfiguration.class)
class PatientPersistenceTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper json;

    @LocalServerPort
    private int port;

    @Test
    void startsWithAllFiveFlywayMigrationsAndBusinessTables() {
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank
                """, String.class)).containsExactly("1", "2", "3", "4", "5");

        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'
                """, String.class)).containsExactlyInAnyOrder(
                "patients", "patient_assignments", "audit_events", "outbox_events", "flyway_schema_history");
    }

    @Test
    void documentsAreUniqueWithinEachType() {
        String number = randomDocument();
        insertPatient("OTHER", number);

        assertViolation("23505", () -> insertPatient("OTHER", number));
        insertPatient("PASSPORT", number);
    }

    @Test
    void rejectsDocumentNumbersWithSurroundingSpaces() {
        assertViolation("23514", () -> insertPatient("OTHER", " TEST-0001 "));
    }

    @Test
    void v5RejectsNonCanonicalDocumentsAndUnsupportedSex() {
        assertViolation("23514", () -> insertPatient("PASSPORT", "mixedCase"));
        UUID patient = insertPatient();
        assertViolation("23514", () -> jdbc.update("UPDATE patients SET sex = 'UNSPECIFIED' WHERE id = ?", patient));
    }

    @Test
    void v5PreflightsLegacyRecordsAndNormalizesOnlyAfterConflictResolution() {
        String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(dataSource).schemas(schema).target("4").load().migrate();
        UUID first = insertLegacyPatient(schema, "\u00A0éß-a\u2003", "UNKNOWN");
        UUID second = insertLegacyPatient(schema, "ÉSS-A", "UNSPECIFIED");
        Flyway flyway = Flyway.configure().dataSource(dataSource).schemas(schema).load();

        assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class)
                .hasMessageContaining("1 unsupported sex values, 0 invalid normalized documents, 1 colliding document groups");
        assertThat(jdbc.queryForObject("SELECT document_number FROM " + schema + ".patients WHERE id = ?", String.class, first))
                .isEqualTo("\u00A0éß-a\u2003");
        assertThat(jdbc.queryForObject("SELECT sex FROM " + schema + ".patients WHERE id = ?", String.class, second))
                .isEqualTo("UNSPECIFIED");

        jdbc.update("UPDATE " + schema + ".patients SET document_number = 'DIFFERENT', sex = 'UNKNOWN' WHERE id = ?", second);
        flyway.migrate();
        assertThat(jdbc.queryForObject("SELECT document_number FROM " + schema + ".patients WHERE id = ?", String.class, first))
                .isEqualTo("ÉSS-A");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + schema + ".patients", Long.class)).isEqualTo(2);
    }

    @Test
    void assignmentsRequireAnExistingPatient() {
        assertViolation("23503", () -> insertAssignment(UUID.randomUUID()));
    }

    @Test
    void allowsOnlyOneOpenAssignmentForEachPatient() {
        UUID patient = insertPatient();
        insertAssignment(patient);

        assertViolation("23505", () -> insertAssignment(patient));
    }

    @Test
    void closingAnAssignmentPreservesItsHistoryAndAllowsTheNextAssignment() {
        UUID patient = insertPatient();
        UUID originalAssignment = insertAssignment(patient);
        jdbc.update("""
                UPDATE patient_assignments
                SET ended_at = assigned_at, ended_by = ?, end_reason = 'Synthetic reassignment'
                WHERE id = ?
                """, UUID.randomUUID(), originalAssignment);
        UUID replacementAssignment = insertAssignment(patient);

        assertThat(jdbc.queryForList("""
                SELECT id FROM patient_assignments WHERE patient_id = ?
                """, UUID.class, patient)).containsExactlyInAnyOrder(originalAssignment, replacementAssignment);
        assertThat(jdbc.queryForList("""
                SELECT id FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL
                """, UUID.class, patient)).containsExactly(replacementAssignment);
    }

    @Test
    void rejectsIncompleteOrBackdatedAssignmentClosure() {
        UUID assignment = insertAssignment(insertPatient());

        assertViolation("23514", () -> jdbc.update("""
                UPDATE patient_assignments SET ended_at = assigned_at WHERE id = ?
                """, assignment));
        assertViolation("23514", () -> jdbc.update("""
                UPDATE patient_assignments SET ended_by = ? WHERE id = ?
                """, UUID.randomUUID(), assignment));
        assertViolation("23514", () -> jdbc.update("""
                UPDATE patient_assignments SET end_reason = 'Synthetic reason' WHERE id = ?
                """, assignment));
        assertViolation("23514", () -> jdbc.update("""
                UPDATE patient_assignments SET ended_at = assigned_at - INTERVAL '1 second', ended_by = ?
                WHERE id = ?
                """, UUID.randomUUID(), assignment));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "status = 'UNKNOWN'",
            "event_version = 0",
            "attempts = -1",
            "next_attempt_at = created_at - INTERVAL '1 second'",
            "status = 'PUBLISHED'",
            "status = 'PUBLISHED', published_at = created_at - INTERVAL '1 second'",
            "published_at = created_at",
            "locked_until = created_at + INTERVAL '1 minute'",
            "locked_by = 'synthetic-worker'",
            "locked_until = created_at + INTERVAL '1 minute', locked_by = ' '",
            "status = 'FAILED', locked_until = created_at + INTERVAL '1 minute', locked_by = 'synthetic-worker'"
    })
    void rejectsInvalidOutboxState(String invalidUpdate) {
        UUID eventId = insertPendingEvent();

        assertViolation("23514", () ->
                jdbc.update("UPDATE outbox_events SET " + invalidUpdate + " WHERE id = ?", eventId));
    }

    @Test
    void permitsAValidRetryAndPublication() {
        UUID eventId = insertPendingEvent();
        assertThat(jdbc.update("""
                UPDATE outbox_events
                SET attempts = attempts + 1, next_attempt_at = created_at + INTERVAL '10 seconds',
                    locked_until = created_at + INTERVAL '1 minute', locked_by = 'synthetic-worker'
                WHERE id = ?
                """, eventId)).isEqualTo(1);
        assertThat(jdbc.update("""
                UPDATE outbox_events
                SET status = 'PUBLISHED', published_at = next_attempt_at, locked_until = NULL, locked_by = NULL
                WHERE id = ?
                """, eventId)).isEqualTo(1);
    }

    @Test
    void allowsOnlyMinimalHealthEndpointsAnonymously() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (String path : new String[]{"/actuator/health", "/actuator/health/liveness",
                    "/actuator/health/readiness"}) {
                var response = get(client, path);
                assertThat(response.statusCode()).as(path).isEqualTo(200);
                var health = json.readTree(response.body());
                assertThat(health.path("status").asString()).as(path).isEqualTo("UP");
                assertThat(health.propertyNames()).as(path).isSubsetOf("status", "groups");
            }

            for (String path : new String[]{"/actuator", "/actuator/health/db", "/actuator/prometheus",
                    "/actuator/env", "/v3/api-docs", "/swagger-ui/index.html", "/api/v1/patients"}) {
                assertThat(get(client, path).statusCode()).as(path).isEqualTo(401);
            }
        }
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private UUID insertPatient() {
        return insertPatient("OTHER", randomDocument());
    }

    private static String randomDocument() {
        return UUID.randomUUID().toString().substring(0, 30).toUpperCase(Locale.ROOT);
    }

    private UUID insertLegacyPatient(String schema, String document, String sex) {
        UUID id = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO %s.patients (id, document_type, document_number, first_name, last_name, birth_date,
                                         sex, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'OTHER', ?, 'Legacy', 'Synthetic', DATE '1990-01-01', ?, 'ACTIVE',
                        ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """.formatted(schema), id, document, sex, actor, actor);
        return id;
    }

    private UUID insertPatient(String documentType, String documentNumber) {
        UUID id = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO patients (id, document_type, document_number, first_name, last_name, birth_date,
                                      sex, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, 'Synthetic', 'Patient', DATE '1990-01-01', 'UNKNOWN', 'ACTIVE',
                        ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, documentType, documentNumber, actor, actor);
        return id;
    }

    private UUID insertAssignment(UUID patient) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO patient_assignments (id, patient_id, doctor_id, assigned_by, assigned_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, id, patient, UUID.randomUUID(), UUID.randomUUID());
        return id;
    }

    private UUID insertPendingEvent() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO outbox_events (id, aggregate_id, event_type, event_version, payload, status,
                                           next_attempt_at, created_at)
                VALUES (?, ?, 'SyntheticTestEvent', 1, '{}'::jsonb, 'PENDING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, UUID.randomUUID());
        return id;
    }

    private static void assertViolation(String sqlState, Runnable statement) {
        assertThatThrownBy(statement::run)
                .isInstanceOfSatisfying(DataIntegrityViolationException.class, error ->
                        assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                                sqlError -> assertThat(sqlError.getSQLState()).isEqualTo(sqlState)));
    }

}
