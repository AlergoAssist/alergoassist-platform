package com.alergoassist.patient;

import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.application.RequestActor;
import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import com.nimbusds.jose.JWSAlgorithm;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.alergoassist.patient.PatientTestConfiguration.token;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "springdoc.api-docs.enabled=true", "patient.security.allowed-origins=https://clinic.example.test"
})
@ActiveProfiles("test")
@Import(PatientTestConfiguration.class)
class PatientApiTests {

    private static final String PATH = "/api/v1/patients";
    private static final String CORRELATION_ID = "X-Correlation-ID";
    private static final UUID ASSISTANT = UUID.randomUUID();
    private static final List<String> ALL_PERMISSIONS =
            List.of("PATIENT_CREATE", "PATIENT_UPDATE", "PATIENT_READ", "PATIENT_ASSIGN", "DOCTOR_VERIFY");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort private int port;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PatientService service;
    @Autowired private TransactionTemplate transaction;
    @Autowired private PatientHttpStub dependencies;

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @Test
    void registersAndUpdatesCanonicalDemographicsAndAuditsTheAuthenticatedActors() throws Exception {
        UUID correlation = UUID.randomUUID();
        String document = "X-" + tag();
        var details = demographics("Lifecycle", "  " + document.toLowerCase(java.util.Locale.ROOT) + "  ");
        var created = send("POST", PATH, assistant(), details, correlation.toString());
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode patient = json.readTree(created.body());
        UUID id = uuid(patient, "id");
        assertThat(created.headers().firstValue("Location")).contains(PATH + "/" + id);
        assertThat(created.headers().firstValue(CORRELATION_ID)).contains(correlation.toString());
        assertThat(patient.path("documentNumber").asString()).isEqualTo(document);
        assertThat(patient.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(patient.path("doctorId").isNull()).isTrue();
        assertThat(patient.path("version").asLong()).isZero();
        assertThat(uuid(patient, "createdBy")).isEqualTo(ASSISTANT);
        assertThat(patient.path("address").asString()).isEqualTo("Synthetic address");

        UUID editor = UUID.randomUUID();
        details.put("version", 0);
        details.put("firstName", "Updated");
        var updated = send("PUT", PATH + "/" + id, token(editor, List.of("ASSISTANT"), List.of("PATIENT_UPDATE")), details, null);
        assertThat(updated.statusCode()).isEqualTo(200);
        JsonNode replacement = json.readTree(updated.body());
        assertThat(replacement.path("firstName").asString()).isEqualTo("Updated");
        assertThat(uuid(replacement, "createdBy")).isEqualTo(ASSISTANT);
        assertThat(uuid(replacement, "updatedBy")).isEqualTo(editor);
        assertThat(replacement.path("createdAt")).isEqualTo(patient.path("createdAt"));
        assertThat(replacement.path("version").asLong()).isEqualTo(1);
        assertProblem(send("PUT", PATH + "/" + id, assistant(), details, null), 409);
        assertThat(jdbc.queryForList("""
                SELECT event_type FROM audit_events WHERE resource_id = ? ORDER BY occurred_at
                """, String.class, id)).containsExactly("PATIENT_CREATED", "PATIENT_UPDATED");
        assertThat(jdbc.queryForObject("""
                SELECT correlation_id FROM audit_events WHERE resource_id = ? AND event_type = 'PATIENT_CREATED'
                """, UUID.class, id)).isEqualTo(correlation);
    }

    @Test
    void rejectsNormalizedDuplicatesIncludingInactivePatients() throws Exception {
        String number = "DOC-" + tag();
        UUID id = create("Duplicate", number);
        assertThat(change(id, "INACTIVE", 0).statusCode()).isEqualTo(200);
        assertProblem(send("POST", PATH, assistant(), demographics("Duplicate", "  " + number.toLowerCase(java.util.Locale.ROOT)), null),
                409);
    }

    @Test
    void rejectsInvalidAndServerManagedFields() throws Exception {
        Map<String, Object> valid = demographics("Validation", "DOC-" + tag());
        Map<String, Object> invalid = new LinkedHashMap<>(valid);
        invalid.put("createdBy", UUID.randomUUID().toString());
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        invalid.remove("createdBy");
        invalid.remove("firstName");
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        invalid.put("firstName", "Synthetic");
        invalid.put("sex", "UNSPECIFIED");
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        invalid.put("sex", 0);
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        invalid.put("sex", "FEMALE");
        invalid.put("birthDate", "2999-01-02");
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        invalid.put("birthDate", LocalDate.now().minusYears(5).toString());
        assertProblem(send("POST", PATH, assistant(), invalid, null), 400);
        UUID id = create("Validation", "DOC-" + tag());
        assertProblem(send("PUT", PATH + "/" + id, assistant(), valid, null), 400);
        assertProblem(send("PATCH", PATH + "/" + id + "/status", assistant(),
                Map.of("status", "INACTIVE", "version", 0, "reason", " "), null), 400);
        assertProblem(send("GET", PATH + "?size=101", assistant(), null, null), 400);
        assertProblem(send("GET", PATH + "?sort=documentNumber,asc", assistant(), null, null), 400);
        assertProblem(send("GET", PATH + "?status=INVALID", assistant(), null, null), 400);
        assertProblem(send("GET", PATH + "/invalid-id", assistant(), null, null), 400);
    }

    @Test
    void closesAssignmentsAndKeepsHistoryAcrossRepeatedStatusChanges() throws Exception {
        UUID id = create("Status", "DOC-" + tag());
        UUID doctor = UUID.randomUUID();
        UUID assignmentId = assign(id, doctor, false);

        var deactivated = change(id, "INACTIVE", 0);
        assertThat(deactivated.statusCode()).isEqualTo(200);
        var inactive = json.readTree(deactivated.body());
        assertThat(inactive.path("status").asString()).isEqualTo("INACTIVE");
        assertThat(inactive.path("doctorId").isNull()).isTrue();
        assertThat(inactive.path("version").asLong()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT ended_by FROM patient_assignments WHERE id = ?", UUID.class, assignmentId))
                .isEqualTo(ASSISTANT);
        assertThat(jdbc.queryForObject("SELECT end_reason FROM patient_assignments WHERE id = ?", String.class, assignmentId))
                .isEqualTo("Synthetic status reason");
        assertProblem(change(id, "INACTIVE", 0), 409);
        assertThat(json.readTree(change(id, "INACTIVE", 1).body()).path("version").asLong()).isEqualTo(1);
        assertThat(change(id, "ACTIVE", 1).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patient_assignments WHERE patient_id = ?", Integer.class, id))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL
                """, Integer.class, id)).isZero();
        assertThat(jdbc.queryForList("SELECT event_type FROM audit_events WHERE resource_id = ? ORDER BY occurred_at",
                String.class, id)).containsExactly("PATIENT_CREATED", "PATIENT_DEACTIVATED", "PATIENT_ACTIVATED");
    }

    @Test
    void rollsBackDeactivationIfAssignmentClosureFails() throws Exception {
        UUID id = create("Rollback", "DOC-" + tag());
        UUID assignmentId = assign(id, UUID.randomUUID(), true);

        assertProblem(change(id, "INACTIVE", 0), 500);
        assertThat(jdbc.queryForObject("SELECT status FROM patients WHERE id = ?", String.class, id)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT version FROM patients WHERE id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT ended_at IS NULL FROM patient_assignments WHERE id = ?",
                Boolean.class, assignmentId)).isTrue();
        assertThat(jdbc.queryForList("SELECT event_type FROM audit_events WHERE resource_id = ?", String.class, id))
                .containsExactly("PATIENT_CREATED");
    }

    @Test
    void patientAndAuditInsertRollBackTogether() {
        UUID correlation = UUID.randomUUID();
        var actor = new RequestActor(ASSISTANT, Set.of("ASSISTANT"), Set.of("PATIENT_CREATE"), correlation);
        UUID id = transaction.execute(status -> {
            var details = new PatientDetails(DocumentType.OTHER, "DOC-" + tag(), "Synthetic", "Rollback",
                    LocalDate.of(1990, 1, 1), PatientSex.UNKNOWN, null, null, null, null, null, null, null);
            UUID patientId = service.register(details, actor).patient().id();
            status.setRollbackOnly();
            return patientId;
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patients WHERE id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE correlation_id = ?", Long.class, correlation))
                .isZero();
    }

    @Test
    void concurrentUpdatesWithTheSameVersionHaveOneWinner() throws Exception {
        UUID id = create("Concurrent", "DOC-" + tag());
        String editor = assistant();
        var first = demographics("Concurrent", "DOC-" + tag());
        first.put("version", 0);
        var second = demographics("Concurrent", "DOC-" + tag());
        second.put("version", 0);
        var a = HTTP.sendAsync(request("PUT", PATH + "/" + id, editor, first, null), HttpResponse.BodyHandlers.ofString());
        var b = HTTP.sendAsync(request("PUT", PATH + "/" + id, editor, second, null), HttpResponse.BodyHandlers.ofString());

        CompletableFuture.allOf(a, b).get(20, TimeUnit.SECONDS);
        assertThat(List.of(a.join().statusCode(), b.join().statusCode())).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE resource_id = ? AND event_type = 'PATIENT_UPDATED'
                """, Long.class, id)).isEqualTo(1);
    }

    @Test
    void enforcesResourceScopesProjectionAndScopedPaginationForAllRoles() throws Exception {
        String search = "Scope" + tag();
        UUID doctor = UUID.randomUUID();
        UUID otherDoctor = UUID.randomUUID();
        UUID mine = create(search, "DOC-" + tag());
        UUID other = create(search, "DOC-" + tag());
        UUID inactive = create(search, "DOC-" + tag());
        UUID unassigned = create(search, "DOC-" + tag());
        assign(mine, doctor, false);
        assign(other, otherDoctor, false);
        assertThat(change(inactive, "INACTIVE", 0).statusCode()).isEqualTo(200);

        String doctorToken = token(doctor, List.of("DOCTOR"), List.of("PATIENT_READ"));
        String nurseToken = token(UUID.randomUUID(), List.of("NURSE"), List.of("PATIENT_READ"));
        String multiToken = token(doctor, List.of("ADMIN", "DOCTOR", "NURSE"), List.of("PATIENT_READ"));
        String adminToken = token(UUID.randomUUID(), List.of("ADMIN"), ALL_PERMISSIONS);
        String scoped = PATH + "?search=" + search + "&size=1";
        assertThat(page(scoped, doctorToken).path("totalElements").asLong()).isEqualTo(1);
        assertThat(page(scoped, nurseToken).path("totalElements").asLong()).isEqualTo(3);
        assertThat(page(scoped, assistant()).path("totalElements").asLong()).isEqualTo(4);
        assertThat(page(scoped + "&doctorId=" + doctor, assistant()).path("totalElements").asLong()).isEqualTo(1);
        assertThat(page(scoped + "&status=INACTIVE", nurseToken).path("totalElements").asLong()).isZero();
        JsonNode first = page(scoped, multiToken);
        JsonNode next = page(scoped + "&page=1", multiToken);
        JsonNode last = page(scoped + "&page=2", multiToken);
        assertThat(first.path("totalPages").asLong()).isEqualTo(3);
        assertThat(List.of(uuid(first.path("content").get(0), "id"), uuid(next.path("content").get(0), "id"),
                uuid(last.path("content").get(0), "id"))).doesNotHaveDuplicates().containsExactlyInAnyOrder(mine, other, unassigned);
        assertThat(getPatient(mine, multiToken).has("documentNumber")).isTrue();
        assertThat(getPatient(mine, doctorToken).has("address")).isFalse();
        assertThat(getPatient(other, multiToken).propertyNames())
                .containsExactlyInAnyOrder("firstName", "lastName", "birthDate", "sex", "id", "status", "doctorId");
        assertThat(getPatient(mine, nurseToken).has("email")).isFalse();
        assertThat(getPatient(inactive, assistant()).path("status").asString()).isEqualTo("INACTIVE");
        var assistantAdmin = token(ASSISTANT, List.of("ADMIN", "ASSISTANT"), List.of("PATIENT_READ"));
        assertThat(getPatient(inactive, assistantAdmin).has("address")).isTrue();
        assertProblem(send("GET", PATH + "/" + other, doctorToken, null, null), 404);
        assertProblem(send("GET", PATH + "/" + inactive, nurseToken, null, null), 404);
        assertProblem(send("GET", PATH + "/" + UUID.randomUUID(), assistant(), null, null), 404);
        assertProblem(send("GET", scoped + "&doctorId=" + doctor, multiToken, null, null), 403);
        assertProblem(send("GET", PATH, adminToken, null, null), 403);
        assertProblem(send("GET", PATH, token(ASSISTANT, List.of("ASSISTANT"), List.of()), null, null), 403);
        assertProblem(send("POST", PATH, token(doctor, List.of("DOCTOR"), ALL_PERMISSIONS), Map.of(), null), 403);
        assertProblem(send("PUT", PATH + "/" + mine, nurseToken, Map.of(), null), 403);
    }

    @Test
    void exposesOnlyEligiblePatientsAndCurrentAssignmentsForAppointments() throws Exception {
        String search = "Appointment" + tag();
        UUID doctor = UUID.randomUUID();
        UUID otherDoctor = UUID.randomUUID();
        UUID eligible = create(search + "A", "DOC-" + tag());
        UUID other = create(search + "B", "DOC-" + tag());
        UUID unassigned = create(search + "C", "DOC-" + tag());
        UUID inactive = create(search + "D", "DOC-" + tag());
        UUID assignment = assign(eligible, doctor, false);
        assign(other, otherDoctor, false);
        assign(inactive, doctor, false);
        assertThat(change(inactive, "INACTIVE", 0).statusCode()).isEqualTo(200);

        String path = "/internal/v1/appointments/patients";
        var permission = List.of("PATIENT_APPOINTMENT_CONTEXT");
        String administrator = token(UUID.randomUUID(), List.of("ADMIN"), permission);
        String staff = token(ASSISTANT, List.of("ASSISTANT"), permission);
        String specialist = token(doctor, List.of("DOCTOR"), permission);
        String nurse = token(UUID.randomUUID(), List.of("NURSE"), permission);
        String query = path + "?search=" + search + "&size=1";

        for (String authorized : List.of(administrator, staff, specialist)) {
            var response = send("GET", path + "/" + eligible, authorized, null, null);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body())).isEqualTo(json.valueToTree(Map.of(
                    "patientId", eligible.toString(), "firstName", "Synthetic", "lastName", search + "A",
                    "patientStatus", "ACTIVE", "doctorId", doctor.toString(), "assignmentId", assignment.toString())));
        }
        for (UUID excluded : List.of(inactive, unassigned, UUID.randomUUID())) {
            assertProblem(send("GET", path + "/" + excluded, staff, null, null), 404);
        }
        assertProblem(send("GET", path + "/" + other, specialist, null, null), 404);
        assertProblem(send("GET", path + "/" + eligible, nurse, null, null), 403);
        assertProblem(send("GET", path, nurse, null, null), 403);
        assertProblem(send("GET", path, assistant(), null, null), 403);
        assertProblem(send("GET", path, null, null, null), 401);
        assertProblem(send("GET", path + "?doctorId=" + otherDoctor, specialist, null, null), 400);
        assertProblem(send("GET", path + "?size=101", staff, null, null), 400);
        assertProblem(send("GET", path + "?page=10001", staff, null, null), 400);

        var first = page(query, administrator);
        assertThat(first.path("totalElements").asLong()).isEqualTo(2);
        assertThat(first.path("totalPages").asLong()).isEqualTo(2);
        assertThat(uuid(first.path("content").get(0), "patientId")).isEqualTo(eligible);
        assertThat(uuid(page(query + "&page=1", staff).path("content").get(0), "patientId")).isEqualTo(other);
        var scoped = page(query, specialist);
        assertThat(scoped.path("totalElements").asLong()).isEqualTo(1);
        assertThat(uuid(scoped.path("content").get(0), "patientId")).isEqualTo(eligible);
        assertThat(page(path + "?search=" + search + "%25", staff).path("totalElements").asLong()).isZero();
    }

    @Test
    void verifiesActivePatientsForReschedulingWithoutDisclosingCurrentAssignmentOrDemographics() throws Exception {
        UUID patient = create("Historical", "DOC-" + tag());
        UUID originalDoctor = UUID.randomUUID();
        UUID newDoctor = UUID.randomUUID();
        UUID original = assign(patient, originalDoctor, false);
        jdbc.update("""
                UPDATE patient_assignments SET ended_at = assigned_at, ended_by = assigned_by WHERE id = ?
                """, original);
        assign(patient, newDoctor, false);
        UUID unassigned = create("Unassigned", "DOC-" + tag());
        var permission = List.of("PATIENT_APPOINTMENT_CONTEXT");
        String originalToken = token(originalDoctor, List.of("DOCTOR"), permission);
        String otherToken = token(UUID.randomUUID(), List.of("DOCTOR"), permission);
        String administrative = token(UUID.randomUUID(), List.of("ADMIN"), permission);
        String nurse = token(UUID.randomUUID(), List.of("NURSE"), permission);
        String path = "/internal/v1/appointments/patients/" + patient;
        String eligibility = path + "/rescheduling-eligibility";
        var allowed = send("GET", eligibility, originalToken, null, null);
        assertThat(allowed.statusCode()).isEqualTo(204);
        assertThat(allowed.body()).isEmpty();
        assertProblem(send("GET", path, originalToken, null, null), 404);
        assertProblem(send("GET", eligibility, otherToken, null, null), 404);
        assertProblem(send("GET", eligibility, nurse, null, null), 403);
        assertThat(send("GET", "/internal/v1/appointments/patients/" + unassigned + "/rescheduling-eligibility",
                administrative, null, null).statusCode()).isEqualTo(204);
        assertThat(change(patient, "INACTIVE", 0).statusCode()).isEqualTo(200);
        assertProblem(send("GET", eligibility, originalToken, null, null), 404);
        var display = send("GET", path + "/display-name", originalToken, null, null);
        assertThat(display.statusCode()).isEqualTo(200);
        assertThat(json.readTree(display.body()).propertyNames())
                .containsExactlyInAnyOrder("patientId", "firstName", "lastName");
        assertProblem(send("GET", path + "/display-name", otherToken, null, null), 404);
        assertProblem(send("GET", path + "/display-name", nurse, null, null), 403);
    }

    @Test
    void rejectsInvalidJwtClaimsSignaturesAndAlgorithmsWithSafeProblems() throws Exception {
        List<String> assistantRole = List.of("ASSISTANT");
        Instant now = Instant.now();
        List<String> invalid = List.of(
                "synthetic-opaque-refresh",
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, JWSAlgorithm.RS256, false),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, JWSAlgorithm.RS512, true),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.issuer("urn:wrong")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.audience("wrong-api")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.expirationTime(Date.from(now.minusSeconds(1)))),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.issueTime(Date.from(now.plusSeconds(60)))),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.notBeforeTime(Date.from(now.plusSeconds(60)))),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.expirationTime(Date.from(now.plusSeconds(901)))),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.claim("token_use", "refresh")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.claim("sid", "1-1-1-1-1")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.subject("invalid")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.claim("roles", "ASSISTANT")),
                token(ASSISTANT, assistantRole, ALL_PERMISSIONS, c -> c.claim("permissions", List.of(10)))
        );
        for (String credential : invalid) {
            var response = send("GET", PATH, credential, null, null);
            assertProblem(response, 401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            assertThat(response.body().contains(credential)).as("Problem Details omits the credential").isFalse();
        }
        assertProblem(send("GET", PATH, null, null, null), 401);
    }

    @Test
    void propagatesCorrelationToProblemsAndAuditsDenialsUsingTheAuthenticatedActor() throws Exception {
        UUID correlation = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        var forbidden = send("GET", PATH, token(admin, List.of("ADMIN"), ALL_PERMISSIONS), null, correlation.toString());
        assertProblem(forbidden, 403);
        assertThat(forbidden.headers().firstValue(CORRELATION_ID)).contains(correlation.toString());
        assertThat(jdbc.queryForObject("""
                SELECT actor_user_id FROM audit_events WHERE correlation_id = ? AND event_type = 'ACCESS_DENIED'
                """, UUID.class, correlation)).isEqualTo(admin);
        var unauthorized = send("GET", PATH, null, null, "invalid-correlation");
        assertProblem(unauthorized, 401);
        assertThat(unauthorized.body()).doesNotContain("invalid-correlation");
    }

    @Test
    void exposesMetricsAndGeneratedDocsToExplicitlyAuthorizedAdmin() throws Exception {
        String admin = token(UUID.randomUUID(), List.of("ADMIN"), List.of());
        String marker = "Metric" + tag();
        UUID patient = create(marker, "DOC-" + tag());
        getPatient(patient, assistant());
        assertThat(send("GET", "/actuator/health/readiness", null, null, null).statusCode()).isEqualTo(200);
        assertProblem(send("GET", "/actuator/prometheus", null, null, null), 401);
        assertProblem(send("GET", "/actuator/prometheus", assistant(), null, null), 403);
        assertProblem(send("GET", "/actuator/prometheus",
                token(UUID.randomUUID(), List.of("NURSE"), List.of("ROLE_ADMIN")), null, null), 403);
        var metrics = send("GET", "/actuator/prometheus", admin, null, null);
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body().contains("uri=\"/api/v1/patients/{id}\"")).as("Route template appears in metrics").isTrue();
        assertThat(metrics.body().contains(patient.toString()) || metrics.body().contains(marker))
                .as("Metrics omit patient identifiers").isFalse();
        assertProblem(send("GET", "/v3/api-docs", assistant(), null, null), 403);
        var docs = send("GET", "/v3/api-docs", admin, null, null);
        assertThat(docs.statusCode()).isEqualTo(200);
        JsonNode paths = json.readTree(docs.body()).path("paths");
        String appointmentContexts = "/internal/v1/appointments/patients";
        assertThat(paths.propertyNames()).containsExactlyInAnyOrder(PATH, PATH + "/{id}", PATH + "/{id}/status",
                PATH + "/{id}/assignment", PATH + "/{id}/assignments", appointmentContexts, appointmentContexts + "/{id}",
                appointmentContexts + "/{id}/rescheduling-eligibility", appointmentContexts + "/{id}/display-name");
        assertThat(paths.path(PATH).propertyNames()).containsExactlyInAnyOrder("get", "post");
        assertThat(paths.path(PATH + "/{id}").propertyNames()).containsExactlyInAnyOrder("get", "put");
        assertThat(paths.path(PATH + "/{id}/status").propertyNames()).containsExactly("patch");
        assertThat(paths.path(PATH + "/{id}/assignment").path("put").path("operationId").asText()).isEqualTo("assignDoctor");
        assertThat(paths.path(PATH + "/{id}/assignments").path("get").path("operationId").asText()).isEqualTo("listAssignments");
        assertThat(paths.path(appointmentContexts).path("get").path("operationId").asText())
                .isEqualTo("searchAppointmentPatientContexts");
        assertThat(paths.path(appointmentContexts + "/{id}").path("get").path("operationId").asText())
                .isEqualTo("getAppointmentPatientContext");
    }

    @Test
    void usesAnExplicitBearerOnlyCorsPolicy() throws Exception {
        var allowed = cors("https://clinic.example.test");
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Origin")).contains("https://clinic.example.test");
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
        assertProblem(cors("https://elsewhere.example.test"), 403);
    }

    @Test
    void assignsReassignsAndPagesHistoryWithContractEvents() throws Exception {
        UUID patient = create("Assign", "DOC-" + tag());
        UUID firstDoctor = UUID.randomUUID();
        UUID secondDoctor = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        String token = assistant();
        var initial = send("PUT", assignmentPath(patient), token, assignmentBody(firstDoctor, 0, null), correlation.toString());
        assertThat(initial.statusCode()).isEqualTo(200);
        JsonNode first = json.readTree(initial.body());
        UUID firstAssignment = uuid(first.path("assignment"), "id");
        assertThat(first.path("version").asLong()).isEqualTo(1);
        assertThat(first.path("assignment").path("active").asBoolean()).isTrue();
        assertThat(first.path("assignment").path("endedAt").isNull()).isTrue();
        var relay = dependencies.identityCalls.stream().filter(call -> call.path().contains(firstDoctor.toString())).findFirst()
                .orElseThrow();
        assertThat(("Bearer " + token).equals(relay.token())).as("Identity receives the expected bearer header").isTrue();
        assertThat(relay.correlation()).isEqualTo(correlation.toString());
        assertThat(relay.secret() == null && relay.cookie() == null).as("Identity relay omits the webhook secret and cookies")
                .isTrue();
        assertEvent(patient, firstAssignment, firstDoctor, null, correlation, "INITIAL");

        assertThat(putAssignment(patient, firstDoctor, 0, "Repeated request").body()).isEqualTo(initial.body());
        assertThat(eventCount(patient)).isEqualTo(1);
        assertProblem(putAssignment(patient, secondDoctor, 0, "Replacement"), 409);
        assertProblem(putAssignment(patient, secondDoctor, 1, " "), 400);
        var changed = putAssignment(patient, secondDoctor, 1, "  Replacement  ");
        assertThat(changed.statusCode()).isEqualTo(200);
        JsonNode second = json.readTree(changed.body());
        UUID secondAssignment = uuid(second.path("assignment"), "id");
        assertThat(second.path("version").asLong()).isEqualTo(2);
        UUID replacementCorrelation = UUID.fromString(changed.headers().firstValue(CORRELATION_ID).orElseThrow());
        assertEvent(patient, secondAssignment, secondDoctor, firstDoctor, replacementCorrelation, "REASSIGNMENT");

        String history = PATH + "/" + patient + "/assignments";
        JsonNode recent = page(history + "?size=1", token);
        assertThat(recent.path("totalElements").asInt()).isEqualTo(2);
        assertThat(recent.path("totalPages").asInt()).isEqualTo(2);
        assertThat(uuid(recent.path("content").get(0), "id")).isEqualTo(secondAssignment);
        JsonNode old = page(history + "?size=1&page=1", token).path("content").get(0);
        assertThat(uuid(old, "id")).isEqualTo(firstAssignment);
        assertThat(old.path("active").asBoolean()).isFalse();
        assertThat(old.path("endedAt")).isEqualTo(second.path("assignment").path("assignedAt"));
        assertThat(old.path("endReason").asText()).isEqualTo("Replacement");
        assertThat(page(history, token).path("size").asInt()).isEqualTo(20);
        assertProblem(send("GET", history + "?size=101", token, null, null), 400);
        assertThat(jdbc.queryForList("""
                SELECT event_type FROM audit_events WHERE resource_id = ? AND event_type IN ('PATIENT_ASSIGNED', 'PATIENT_REASSIGNED')
                ORDER BY occurred_at
                """, String.class, patient)).containsExactly("PATIENT_ASSIGNED", "PATIENT_REASSIGNED");
    }

    @Test
    void rejectsUnauthorizedInactiveAndMissingPatientsAndCreatesInitialAssignmentAfterReactivation() throws Exception {
        UUID patient = create("AssignRules", "DOC-" + tag());
        UUID doctor = UUID.randomUUID();
        for (String credential : List.of(
                token(ASSISTANT, List.of("ASSISTANT"), List.of("PATIENT_ASSIGN")),
                token(ASSISTANT, List.of("ASSISTANT"), List.of("DOCTOR_VERIFY")),
                token(ASSISTANT, List.of("ADMIN"), ALL_PERMISSIONS))) {
            assertProblem(send("PUT", assignmentPath(patient), credential, assignmentBody(doctor, 0, null), null), 403);
        }
        String doctorToken = token(doctor, List.of("DOCTOR"), List.of("PATIENT_READ"));
        assertProblem(send("GET", PATH + "/" + patient + "/assignments", doctorToken, null, null), 403);
        assertProblem(putAssignment(UUID.randomUUID(), doctor, 0, null), 404);
        assertThat(putAssignment(patient, doctor, 0, null).statusCode()).isEqualTo(200);
        assertThat(change(patient, "INACTIVE", 1).statusCode()).isEqualTo(200);
        assertProblem(putAssignment(patient, doctor, 2, null), 409);
        assertThat(change(patient, "ACTIVE", 2).statusCode()).isEqualTo(200);
        var reactivated = putAssignment(patient, doctor, 3, null);
        assertThat(reactivated.statusCode()).isEqualTo(200);
        UUID assignment = uuid(json.readTree(reactivated.body()).path("assignment"), "id");
        UUID correlation = UUID.fromString(reactivated.headers().firstValue(CORRELATION_ID).orElseThrow());
        assertEvent(patient, assignment, doctor, null, correlation, "INITIAL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL",
                Integer.class, patient)).isEqualTo(1);
    }

    @Test
    void mapsIdentityResponsesAndNeverRetriesOrFollowsRedirects() throws Exception {
        UUID patient = create("MapIdentity", "DOC-" + tag());
        UUID doctor = UUID.randomUUID();
        var replies = List.of(
                new PatientHttpStub.Reply(404, ""), new PatientHttpStub.Reply(401, ""), new PatientHttpStub.Reply(403, ""),
                new PatientHttpStub.Reply(429, ""), new PatientHttpStub.Reply(500, ""), new PatientHttpStub.Reply(200, "{"),
                new PatientHttpStub.Reply(200, PatientHttpStub.verification(UUID.randomUUID(), "ACTIVE", "[\"DOCTOR\"]")),
                new PatientHttpStub.Reply(200, PatientHttpStub.verification(doctor, "UNEXPECTED", "[]")),
                new PatientHttpStub.Reply(200, PatientHttpStub.verification(doctor, "INACTIVE", "[\"DOCTOR\"]")),
                new PatientHttpStub.Reply(200, PatientHttpStub.verification(doctor, "ACTIVE", "[]")),
                new PatientHttpStub.Reply(302, "", dependencies.origin() + "/redirected", null, null));
        int[] expected = {422, 401, 403, 503, 503, 502, 502, 502, 422, 422, 502};
        long before = identityCalls(doctor);
        int redirects = dependencies.webhookCalls.size();
        for (int index = 0; index < replies.size(); index++) {
            dependencies.identityReplies.put(doctor, replies.get(index));
            assertProblem(putAssignment(patient, doctor, 0, null), expected[index]);
        }
        var release = new CountDownLatch(1);
        dependencies.identityReplies.put(doctor, new PatientHttpStub.Reply(200,
                PatientHttpStub.verification(doctor, "ACTIVE", "[\"DOCTOR\"]"), null, null, release));
        try {
            assertProblem(putAssignment(patient, doctor, 0, null), 503);
        } finally {
            release.countDown();
            dependencies.identityReplies.remove(doctor);
        }
        assertThat(identityCalls(doctor) - before).isEqualTo(replies.size() + 1L);
        assertThat(dependencies.webhookCalls.size()).isEqualTo(redirects);
        assertThat(eventCount(patient)).isZero();
    }

    @Test
    void rejectsOversizedIdentityResponseBeforeItsStreamFinishes() throws Exception {
        UUID patient = create("OversizedVerification", "DOC-" + tag());
        UUID doctor = UUID.randomUUID();
        var release = new CountDownLatch(1);
        dependencies.identityReplies.put(doctor, new PatientHttpStub.Reply(200, " ".repeat(8193),
                null, null, release, true));
        try {
            var response = HTTP.sendAsync(request("PUT", assignmentPath(patient), assistant(),
                    assignmentBody(doctor, 0, null), null), HttpResponse.BodyHandlers.ofString());
            assertProblem(response.get(5, TimeUnit.SECONDS), 502);
        } finally {
            release.countDown();
            dependencies.identityReplies.remove(doctor);
        }
        assertThat(identityCalls(doctor)).isEqualTo(1);
        assertThat(eventCount(patient)).isZero();
    }

    @Test
    void serializesCompetingAssignmentsToTheSamePatient() throws Exception {
        UUID patient = create("AssignmentRace", "DOC-" + tag());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        pauseVerification(first, entered, release);
        pauseVerification(second, entered, release);
        String token = assistant();
        var a = HTTP.sendAsync(request("PUT", assignmentPath(patient), token, assignmentBody(first, 0, null), null),
                HttpResponse.BodyHandlers.ofString());
        var b = HTTP.sendAsync(request("PUT", assignmentPath(patient), token, assignmentBody(second, 0, null), null),
                HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
        CompletableFuture.allOf(a, b).get(10, TimeUnit.SECONDS);
        assertThat(List.of(a.join().statusCode(), b.join().statusCode())).containsExactlyInAnyOrder(200, 409);
        assertThat(eventCount(patient)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL",
                Integer.class, patient)).isEqualTo(1);
    }

    @Test
    void rechecksPatientAfterVerificationWhileDeactivationCommits() throws Exception {
        UUID patient = create("DeactivationRace", "DOC-" + tag());
        UUID doctor = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        pauseVerification(doctor, entered, release);
        var pending = HTTP.sendAsync(request("PUT", assignmentPath(patient), assistant(), assignmentBody(doctor, 0, null),
                null), HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(change(patient, "INACTIVE", 0).statusCode()).isEqualTo(200);
        } finally {
            release.countDown();
        }
        assertProblem(pending.get(10, TimeUnit.SECONDS), 409);
        assertThat(jdbc.queryForObject("SELECT status FROM patients WHERE id = ?", String.class, patient)).isEqualTo("INACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL",
                Integer.class, patient)).isZero();
        assertThat(eventCount(patient)).isZero();
    }

    @Test
    void rollsBackReassignmentPatientVersionAndAuditWhenOutboxInsertFails() throws Exception {
        UUID patient = create("AssignmentRollback", "DOC-" + tag());
        UUID original = UUID.randomUUID();
        assertThat(putAssignment(patient, original, 0, null).statusCode()).isEqualTo(200);
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT reject_assignment_fixture CHECK (aggregate_id <> '"
                + patient + "'::uuid) NOT VALID");
        try {
            assertProblem(putAssignment(patient, UUID.randomUUID(), 1, "Replacement"), 500);
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_assignment_fixture");
        }
        assertThat(jdbc.queryForObject("SELECT doctor_id FROM patient_assignments WHERE patient_id = ? AND ended_at IS NULL",
                UUID.class, patient)).isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT version FROM patients WHERE id = ?", Long.class, patient)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE resource_id = ? AND event_type = 'PATIENT_REASSIGNED'",
                Integer.class, patient)).isZero();
        assertThat(eventCount(patient)).isEqualTo(1);
    }

    private void assertEvent(UUID patient, UUID assignment, UUID doctor, UUID previous, UUID correlation, String type) {
        UUID eventId = jdbc.queryForObject("SELECT id FROM outbox_events WHERE payload ->> 'correlationId' = ?", UUID.class,
                correlation.toString());
        String raw = jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE id = ?", String.class, eventId);
        JsonNode event = json.readTree(raw);
        assertThat(event.propertyNames()).containsExactlyInAnyOrder("eventId", "eventType", "eventVersion", "source",
                "occurredAt", "correlationId", "data");
        assertThat(uuid(event, "eventId")).isEqualTo(eventId);
        assertThat(event.path("eventType").asText()).isEqualTo("PatientAssigned");
        assertThat(event.path("eventVersion").asInt()).isEqualTo(1);
        assertThat(event.path("source").asText()).isEqualTo("patient-service");
        assertThat(event.path("occurredAt").asText()).endsWith("Z");
        assertThat(Instant.parse(event.path("occurredAt").asText())).isNotNull();
        assertThat(uuid(event, "correlationId")).isEqualTo(correlation);
        JsonNode data = event.path("data");
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("patientId", "assignmentId", "doctorId",
                "previousDoctorId", "assignedBy", "assignmentType");
        assertThat(uuid(data, "patientId")).isEqualTo(patient);
        assertThat(uuid(data, "assignmentId")).isEqualTo(assignment);
        assertThat(uuid(data, "doctorId")).isEqualTo(doctor);
        assertThat(uuid(data, "assignedBy")).isEqualTo(ASSISTANT);
        assertThat(data.path("assignmentType").asText()).isEqualTo(type);
        assertThat(previous == null ? data.path("previousDoctorId").isNull() : previous.equals(uuid(data, "previousDoctorId")))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM outbox_events WHERE id = ?", String.class, eventId)).isEqualTo("PENDING");
    }

    private long identityCalls(UUID doctor) {
        return dependencies.identityCalls.stream().filter(call -> call.path().contains(doctor.toString())).count();
    }

    private long eventCount(UUID patient) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?", Long.class, patient);
    }

    private void pauseVerification(UUID doctor, CountDownLatch entered, CountDownLatch release) {
        dependencies.identityReplies.put(doctor, new PatientHttpStub.Reply(200,
                PatientHttpStub.verification(doctor, "ACTIVE", "[\"DOCTOR\"]"), null, entered, release));
    }

    private HttpResponse<String> putAssignment(UUID patient, UUID doctor, int version, String reason) throws Exception {
        return send("PUT", assignmentPath(patient), assistant(), assignmentBody(doctor, version, reason), null);
    }

    private String assignmentPath(UUID patient) {
        return PATH + "/" + patient + "/assignment";
    }

    private Map<String, Object> assignmentBody(UUID doctor, int version, String reason) {
        var body = new LinkedHashMap<String, Object>();
        body.put("doctorId", doctor);
        body.put("version", version);
        body.put("reason", reason);
        return body;
    }

    private HttpResponse<String> cors(String origin) throws Exception {
        var preflight = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).header("Origin", origin)
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "authorization")
                .build();
        return HTTP.send(preflight, HttpResponse.BodyHandlers.ofString());
    }

    private UUID create(String lastName, String document) throws Exception {
        var response = send("POST", PATH, assistant(), demographics(lastName, document), null);
        assertThat(response.statusCode()).isEqualTo(201);
        return uuid(json.readTree(response.body()), "id");
    }

    private JsonNode page(String path, String token) throws Exception {
        var result = send("GET", path, token, null, null);
        assertThat(result.statusCode()).isEqualTo(200);
        return json.readTree(result.body());
    }

    private JsonNode getPatient(UUID id, String token) throws Exception {
        return page(PATH + "/" + id, token);
    }

    private UUID assign(UUID patient, UUID doctor, boolean future) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO patient_assignments (id, patient_id, doctor_id, assigned_by, assigned_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 day'))
                """, id, patient, doctor, ASSISTANT, future ? 1 : 0);
        return id;
    }

    private HttpResponse<String> change(UUID id, String status, int version) throws Exception {
        return send("PATCH", PATH + "/" + id + "/status", assistant(),
                Map.of("status", status, "version", version, "reason", "Synthetic status reason"), null);
    }

    private void assertProblem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/problem+json"));
        var body = json.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        assertThat(body.path("type").asString()).isEqualTo("about:blank");
        assertThat(body.path("detail").asString()).isNotBlank();
        assertThat(response.headers().firstValue(CORRELATION_ID)).contains(uuid(body, "correlationId").toString());
        assertThat(body.path("instance").asString()).isEqualTo("urn:uuid:" + uuid(body, "correlationId"));
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance", "correlationId");
    }

    private HttpResponse<String> send(String method, String path, String token, Object body, String correlation)
            throws Exception {
        return HTTP.send(request(method, path, token, body, correlation), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String method, String path, String token, Object body, String correlation) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (correlation != null) {
            request.header(CORRELATION_ID, correlation);
        }
        if (body == null) {
            return request.method(method, HttpRequest.BodyPublishers.noBody()).build();
        }
        return request.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
    }

    private Map<String, Object> demographics(String lastName, String document) {
        return new LinkedHashMap<>(Map.of(
                "documentType", "OTHER", "documentNumber", document, "firstName", "Synthetic", "lastName", lastName,
                "birthDate", "1990-01-01", "sex", "INTERSEX", "email", "synthetic@example.test",
                "phone", "+593 999-000-001", "address", "Synthetic address"));
    }

    private static UUID uuid(JsonNode body, String field) {
        return UUID.fromString(body.path(field).asString());
    }

    private static String assistant() {
        return token(ASSISTANT, List.of("ASSISTANT"), ALL_PERMISSIONS);
    }

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 12).toUpperCase(java.util.Locale.ROOT);
    }
}
