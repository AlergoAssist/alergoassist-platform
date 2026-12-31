package com.alergoassist.identity.infrastructure.config;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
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
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({IdentitySettings.class, ServiceClientSettings.class, NotificationClientSettings.class})
public class JwtConfiguration {
    @Bean
    Clock identityClock() {
        return Clock.systemUTC();
    }

    @Bean
    KeyPair identityKeyPair(IdentitySettings settings) throws Exception {
        if (settings.privateKeyPath() == null || settings.privateKeyPath().isBlank()
                || settings.publicKeyPath() == null || settings.publicKeyPath().isBlank()) {
            throw new IllegalStateException("Both identity JWT key paths are required.");
        }
        KeyFactory factory = KeyFactory.getInstance("RSA");
        RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                new X509EncodedKeySpec(readPem(settings.publicKeyPath(), "PUBLIC KEY")));
        RSAPrivateKey privateKey = (RSAPrivateKey) factory.generatePrivate(
                new PKCS8EncodedKeySpec(readPem(settings.privateKeyPath(), "PRIVATE KEY")));
        if (publicKey.getModulus().bitLength() < 2048 || !publicKey.getModulus().equals(privateKey.getModulus())) {
            throw new IllegalStateException("A matching RSA key pair of at least 2048 bits is required.");
        }
        return new KeyPair(publicKey, privateKey);
    }

    private byte[] readPem(String path, String label) throws java.io.IOException {
        String pem = Files.readString(Path.of(path)).strip();
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        if (!pem.startsWith(begin) || !pem.endsWith(end)) {
            throw new IllegalArgumentException("Invalid JWT key PEM format.");
        }
        return Base64.getMimeDecoder().decode(pem.substring(begin.length(), pem.length() - end.length()));
    }

    @Bean
    JwtEncoder jwtEncoder(KeyPair keyPair) {
        RSAKey key = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                .privateKey((RSAPrivateKey) keyPair.getPrivate()).build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    @Bean("identityJwtDecoder")
    JwtDecoder jwtDecoder(KeyPair keyPair, IdentitySettings settings, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps, new JwtIssuerValidator(settings.issuer()),
                jwt -> validateClaims(jwt, settings, clock)));
        return decoder;
    }

    @Bean("identityNotificationStaffJwtDecoder")
    JwtDecoder notificationStaffJwtDecoder(KeyPair keyPair, IdentitySettings settings,
                                          NotificationClientSettings notification, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setClock(clock);
        String audience = "alergoassist-identity-notification-staff";
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps, new JwtIssuerValidator(settings.issuer()),
                jwt -> validateServiceClaims(jwt, audience, notification.principalId(), clock)));
        return decoder;
    }

    private OAuth2TokenValidatorResult validateClaims(Jwt jwt, IdentitySettings settings, Clock clock) {
        if (jwt.getAudience() != null && jwt.getAudience().contains(settings.audience())
                && jwt.getIssuedAt() != null && !jwt.getIssuedAt().isAfter(clock.instant())
                && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(clock.instant())
                && jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                && !jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(900))
                && "access".equals(jwt.getClaimAsString("token_use"))
                && validUuid(jwt.getSubject()) && validUuid(jwt.getId()) && validUuid(jwt.getClaimAsString("sid"))
                && strings(jwt.getClaims().get("roles")) && strings(jwt.getClaims().get("permissions"))) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid access token claims.", null));
    }

    private OAuth2TokenValidatorResult validateServiceClaims(Jwt jwt, String audience, String principalId, Clock clock) {
        if (jwt.getAudience() != null && jwt.getAudience().contains(audience)
                && jwt.getIssuedAt() != null && !jwt.getIssuedAt().isAfter(clock.instant())
                && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(clock.instant())
                && jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                && !jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(300))
                && "service".equals(jwt.getClaimAsString("token_use"))
                && validUuid(jwt.getSubject()) && validUuid(jwt.getId()) && validUuid(jwt.getClaimAsString("sid"))
                && principalId.equals(jwt.getSubject()) && principalId.equals(jwt.getClaimAsString("sid"))
                && strings(jwt.getClaims().get("roles")) && ((java.util.List<?>) jwt.getClaims().get("roles")).isEmpty()
                && strings(jwt.getClaims().get("permissions"))
                && jwt.getClaimAsStringList("permissions").contains("NOTIFICATION_STAFF_READ")) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid service token claims.", null));
    }

    private boolean validUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean strings(Object claim) {
        return claim instanceof Collection<?> values && values.stream().allMatch(String.class::isInstance);
    }
}
