package com.alergoassist.consultation.infrastructure.config;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import static org.assertj.core.api.Assertions.assertThat;

class ConsultationJwtConfigurationTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void rejectsFutureIssuedAt() {
        assertThat(ConsultationJwtConfiguration.validateClaims(token(NOW.plusSeconds(1), NOW.plusSeconds(300)), "alergoassist-api", CLOCK).hasErrors()).isTrue();
    }

    @Test
    void rejectsExpiredToken() {
        assertThat(ConsultationJwtConfiguration.validateClaims(token(NOW.minusSeconds(300), NOW.minusSeconds(1)), "alergoassist-api", CLOCK).hasErrors()).isTrue();
    }

    @Test
    void rejectsLifetimeLongerThanFifteenMinutes() {
        assertThat(ConsultationJwtConfiguration.validateClaims(token(NOW, NOW.plusSeconds(901)), "alergoassist-api", CLOCK).hasErrors()).isTrue();
    }

    private Jwt token(Instant issuedAt, Instant expiresAt) {
        String id = UUID.randomUUID().toString();
        return Jwt.withTokenValue("synthetic")
                .header("alg", "RS256")
                .issuer("urn:alergoassist:identity")
                .audience(List.of("alergoassist-api"))
                .subject(UUID.randomUUID().toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .claim("jti", id)
                .claim("sid", UUID.randomUUID().toString())
                .claim("token_use", "access")
                .claim("roles", List.of("DOCTOR"))
                .claim("permissions", List.of())
                .build();
    }
}
