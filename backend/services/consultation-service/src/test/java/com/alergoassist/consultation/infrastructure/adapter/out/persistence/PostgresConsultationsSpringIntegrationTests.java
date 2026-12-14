package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.ConsultationServiceApplication;
import com.alergoassist.consultation.domain.Consultation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ConsultationServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresConsultationsSpringIntegrationTests {
    private static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16.16");
    private static Path publicKey;

    @Autowired private PostgresConsultations consultations;
    @Autowired private TransactionTemplate transaction;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        postgres.start();
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var key = generator.generateKeyPair().getPublic().getEncoded();
        publicKey = Files.createTempFile("consultation-jwt-public-", ".pem");
        Files.writeString(publicKey, "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(key) + "\n-----END PUBLIC KEY-----\n");
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("consultation.security.public-key-path", publicKey::toString);
        registry.add("consultation.appointment-origin", () -> "https://appointment.internal");
        registry.add("consultation.grpc.port", () -> "0");
        registry.add("consultation.grpc.require-deadline", () -> "false");
        registry.add("consultation.kafka.enabled", () -> "false");
    }

    @AfterAll
    static void cleanup() throws Exception {
        if (publicKey != null) Files.deleteIfExists(publicKey);
        postgres.stop();
    }

    @Test
    void persistsAndLoadsThroughJpaAdapter() {
        UUID id = UUID.randomUUID(); UUID appointment = UUID.randomUUID(); UUID patient = UUID.randomUUID(); UUID doctor = UUID.randomUUID();
        var consultation = new Consultation(id, appointment, patient, doctor, Consultation.Status.DRAFT, "reason", "symptoms", null, null, null, null, java.time.Instant.now(), null, java.time.Instant.now(), java.time.Instant.now(), 0);
        transaction.executeWithoutResult(status -> consultations.insert(consultation));
        var loaded = transaction.execute(status -> consultations.find(id)).orElseThrow();
        assertThat(loaded.appointmentId()).isEqualTo(appointment);
        assertThat(loaded.patientId()).isEqualTo(patient);
        assertThat(loaded.doctorId()).isEqualTo(doctor);
        assertThat(loaded.status()).isEqualTo(Consultation.Status.DRAFT);
    }
}
