package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsultationPostgresIntegrationTests {
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.16");
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        postgres.start();
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void stop() { postgres.stop(); }

    @BeforeEach
    void cleanDatabase() {
        jdbc.execute("TRUNCATE consultation_outbox, consultation_audit, consultation_operations, consultations CASCADE");
    }

    @Test
    void appliesFlywayAndEnforcesUniqueAppointment() {
        UUID appointment = UUID.randomUUID();
        insertConsultation(appointment);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultations", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> insertConsultation(appointment)).isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultation_operations", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultation_audit", Integer.class)).isZero();
    }

    @Test
    void storesOperationAndAuditWithoutClinicalPayload() {
        UUID consultation = UUID.randomUUID();
        UUID appointment = UUID.randomUUID();
        insertConsultation(appointment, consultation);
        jdbc.update("INSERT INTO consultation_operations (id,operation_key,operation_type,appointment_id,desired_status,status,available_at,created_at,updated_at) VALUES (?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", UUID.randomUUID(), "CREATE:" + appointment, "CREATE", appointment, "IN_CONSULTATION");
        jdbc.update("INSERT INTO consultation_audit (id,consultation_id,actor_id,action,occurred_at,correlation_id) VALUES (?,?,?,'CONSULTATION_CREATED',CURRENT_TIMESTAMP,?)", UUID.randomUUID(), consultation, UUID.randomUUID(), UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT status FROM consultation_operations WHERE operation_key=?", String.class, "CREATE:" + appointment)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultation_audit WHERE consultation_id=?", Integer.class, consultation)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name='consultation_audit' AND column_name IN ('diagnosis','treatment')", Integer.class)).isZero();
    }

    @Test
    void protectsUniqueAppointmentUnderConcurrentWorkers() throws Exception {
        UUID appointment = UUID.randomUUID();
        var barrier = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> concurrentInsert(appointment, barrier));
            var second = workers.submit(() -> concurrentInsert(appointment, barrier));
            assertThat(first.get(10, TimeUnit.SECONDS) ^ second.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM consultations WHERE appointment_id=?", Integer.class, appointment)).isEqualTo(1);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void makesDuplicateOperationsIdempotent() {
        UUID appointment = UUID.randomUUID();
        var operations = new PostgresOperations(jdbc);
        var first = operations.ensureCreate(appointment, java.time.Instant.now());
        var second = operations.ensureCreate(appointment, java.time.Instant.now().plusSeconds(1));
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultation_operations WHERE operation_key=?", Integer.class, "CREATE:" + appointment)).isEqualTo(1);
    }

    private static boolean concurrentInsert(UUID appointment, CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
            insertConsultation(appointment);
            return true;
        } catch (Exception expectedForOneWorker) {
            return false;
        }
    }

    private static void insertConsultation(UUID appointment) { insertConsultation(appointment, UUID.randomUUID()); }
    private static void insertConsultation(UUID appointment, UUID id) {
        jdbc.update("INSERT INTO consultations (id,appointment_id,patient_id,doctor_id,status,started_at,created_at,updated_at) VALUES (?,?,?,?, 'DRAFT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", id, appointment, UUID.randomUUID(), UUID.randomUUID());
    }
}
