package com.alergoassist.identity.infrastructure.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alergoassist.identity.infrastructure.adapter.out.security.JwtTokens;
import com.alergoassist.identity.infrastructure.config.IdentitySettings;
import com.alergoassist.identity.infrastructure.config.ServiceClientSettings;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.server.ResponseStatusException;

class ServiceTokenControllerTests {
    private static final UUID PRINCIPAL = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

    @Test
    void emitsShortLivedServiceTokenWithFixedClaims() throws Exception {
        var controller = controller(new ServiceClientSettings("n8n", "synthetic-secret", PRINCIPAL.toString(),
                "alergoassist-notifications-internal"));

        var response = controller.issue("n8n", "synthetic-secret");
        var jwt = SignedJWT.parse(response.accessToken());

        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo(PRINCIPAL.toString());
        assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("alergoassist-notifications-internal");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("token_use")).isEqualTo("service");
        assertThat(jwt.getJWTClaimsSet().getStringListClaim("permissions"))
                .containsExactly("NOTIFICATION_EVENT_WRITE");
        assertThat(jwt.getJWTClaimsSet().getStringListClaim("roles")).isEmpty();
        assertThat(response.expiresAt()).isEqualTo(NOW.plusSeconds(300));
    }

    @Test
    void rejectsWrongOrMissingCredentialsAndDisabledConfiguration() {
        var controller = controller(new ServiceClientSettings("n8n", "synthetic-secret", PRINCIPAL.toString(), "internal"));
        assertThrows(ResponseStatusException.class, () -> controller.issue("n8n", "wrong"));
        assertThrows(ResponseStatusException.class, () -> controller.issue(null, null));
        var disabled = controller(new ServiceClientSettings("", "", "", "internal"));
        assertThrows(ResponseStatusException.class, () -> disabled.issue("n8n", "synthetic-secret"));
    }

    private static ServiceTokenController controller(ServiceClientSettings client) {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            var key = new RSAKey.Builder((java.security.interfaces.RSAPublicKey) pair.getPublic())
                    .privateKey((java.security.interfaces.RSAPrivateKey) pair.getPrivate()).build();
            var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
            return new ServiceTokenController(client, new JwtTokens(encoder, identitySettings()),
                    Clock.fixed(NOW, ZoneOffset.UTC));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static IdentitySettings identitySettings() {
        return new IdentitySettings("urn:test:identity", "alergoassist-api", "", "", List.of(), true, false,
                30, 2048, java.time.Duration.ofMinutes(1), false);
    }
}
