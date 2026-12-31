package com.alergoassist.patient;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class PatientTestConfiguration {

    static final String ISSUER = "urn:alergoassist:identity";
    static final String AUDIENCE = "alergoassist-api";
    static final String SERVICE_AUDIENCE = "alergoassist-patient-internal";
    static final UUID SERVICE_PRINCIPAL = UUID.fromString("00000000-0000-0000-0000-000000000701");
    private static final KeyPair KEYS = newKeyPair();

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer("postgres:16.16").withDatabaseName("patient_test_db");
    }

    @Bean
    DynamicPropertyRegistrar trustedPublicKey() throws IOException {
        var path = Files.createTempFile("patient-test-public-", ".pem");
        path.toFile().deleteOnExit();
        Files.writeString(path, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n");
        return registry -> {
            registry.add("patient.security.public-key-path", path::toString);
            registry.add("patient.service-client.public-key-path", path::toString);
            registry.add("patient.service-client.issuer", () -> ISSUER);
            registry.add("patient.service-client.audience", () -> SERVICE_AUDIENCE);
            registry.add("patient.service-client.principal-id", () -> SERVICE_PRINCIPAL.toString());
        };
    }

    @Bean
    PatientHttpStub patientHttpStub() throws IOException {
        return new PatientHttpStub();
    }

    @Bean
    DynamicPropertyRegistrar identityFixture(PatientHttpStub stub) {
        return registry -> {
            registry.add("patient.identity.base-url", stub::origin);
            registry.add("patient.identity.allow-local-http", () -> true);
            registry.add("patient.identity.read-timeout-ms", () -> 1000);
        };
    }

    static String token(UUID user, List<String> roles, List<String> permissions) {
        return token(user, roles, permissions, JWSAlgorithm.RS256, KEYS, builder -> {});
    }

    static String contactToken(boolean permission) {
        return token(SERVICE_PRINCIPAL, List.of(), permission ? List.of("PATIENT_NOTIFICATION_EMAIL_READ") : List.of(),
                JWSAlgorithm.RS256, KEYS, builder -> builder.claim("aud", SERVICE_AUDIENCE)
                        .claim("token_use", "service"));
    }

    static String token(UUID user, List<String> roles, List<String> permissions, Consumer<JWTClaimsSet.Builder> change) {
        return token(user, roles, permissions, JWSAlgorithm.RS256, KEYS, change);
    }

    static String token(UUID user, List<String> roles, List<String> permissions, JWSAlgorithm algorithm,
                        boolean trustedKey) {
        return token(user, roles, permissions, algorithm, trustedKey ? KEYS : newKeyPair(), builder -> {});
    }

    private static String token(UUID user, List<String> roles, List<String> permissions, JWSAlgorithm algorithm,
                                KeyPair key, Consumer<JWTClaimsSet.Builder> change) {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().subject(user.toString()).issuer(ISSUER).audience(AUDIENCE)
                .issueTime(Date.from(now.minusSeconds(10))).expirationTime(Date.from(now.plusSeconds(600)))
                .jwtID(UUID.randomUUID().toString()).claim("sid", UUID.randomUUID().toString())
                .claim("token_use", "access").claim("roles", roles).claim("permissions", permissions);
        change.accept(claims);
        var jwt = new SignedJWT(new JWSHeader(algorithm), claims.build());
        try {
            jwt.sign(new RSASSASigner((RSAPrivateKey) key.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign a test token.", e);
        }
    }

    private static KeyPair newKeyPair() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Could not generate a test key.", e);
        }
    }
}
