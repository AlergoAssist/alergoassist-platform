package com.alergoassist.notification.infrastructure.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationSettings.class)
class NotificationJwtConfiguration {
    @Bean
    Clock notificationClock() { return Clock.systemUTC(); }

    @Bean
    JwtDecoder notificationJwtDecoder(NotificationSettings settings, Clock clock) {
        return decoder(settings.security().publicKeyPath(), settings.security().issuer(), settings.security().audience(),
                "access", null, clock);
    }

    @Bean("notificationServiceJwtDecoder")
    JwtDecoder notificationServiceJwtDecoder(NotificationSettings settings, Clock clock) {
        var security = settings.security();
        return decoder(security.publicKeyPath(), security.issuer(), security.serviceAudience(), "service",
                security.servicePrincipalId().isBlank() ? "" : security.servicePrincipalId(), clock);
    }

    private JwtDecoder decoder(String publicKeyPath, String issuer, String audience, String tokenUse,
                               String principalId, Clock clock) {
        if (publicKeyPath.isBlank() || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalStateException("Notification JWT public key, issuer and audience are required.");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(readPublicKey(publicKeyPath))
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps,
                new JwtIssuerValidator(issuer), jwt -> validateClaims(jwt, audience, tokenUse, principalId, clock)));
        return decoder;
    }

    private static RSAPublicKey readPublicKey(String path) {
        try {
            String pem = Files.readString(Path.of(path)).strip();
            String body = pem.replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", "");
            var key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getMimeDecoder().decode(body)));
            if (key instanceof RSAPublicKey rsa && rsa.getModulus().bitLength() >= 2048) return rsa;
        } catch (Exception ignored) { }
        throw new IllegalStateException("Notification JWT requires an X.509 RSA public PEM of at least 2048 bits.");
    }

    private static OAuth2TokenValidatorResult validateClaims(Jwt jwt, String audience, String tokenUse,
                                                             String principalId, Clock clock) {
        var now = clock.instant();
        var claims = jwt.getClaims();
        boolean valid = jwt.getAudience() != null && jwt.getAudience().contains(audience)
                && jwt.getIssuedAt() != null && !jwt.getIssuedAt().isAfter(now)
                && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(now)
                && Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()).compareTo(Duration.ofMinutes(15)) <= 0
                && tokenUse.equals(claims.get("token_use")) && uuid(claims.get("sub"))
                && uuid(claims.get("jti")) && uuid(claims.get("sid"))
                && (principalId == null || (principalId.equals(claims.get("sub")) && principalId.equals(claims.get("sid"))))
                && (principalId == null || claims.get("roles") instanceof Collection<?> roles && roles.isEmpty())
                && strings(claims.get("roles")) && strings(claims.get("permissions"));
        return valid ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid access token claims.", null));
    }
    private static boolean uuid(Object value) { try { return value instanceof String s && UUID.fromString(s).toString().equals(s); } catch (IllegalArgumentException e) { return false; } }
    private static boolean strings(Object value) { return value instanceof Collection<?> values && values.stream().allMatch(String.class::isInstance); }
}
