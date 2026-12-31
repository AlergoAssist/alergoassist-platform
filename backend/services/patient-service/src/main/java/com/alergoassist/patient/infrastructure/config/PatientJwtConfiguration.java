package com.alergoassist.patient.infrastructure.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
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
@EnableConfigurationProperties({PatientJwtConfiguration.Settings.class, PatientServiceClientSettings.class})
class PatientJwtConfiguration {

    @ConfigurationProperties("patient.security")
    record Settings(String publicKeyPath, String issuer, String audience, List<String> allowedOrigins) {
    }

    @Bean
    Clock patientClock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtDecoder patientJwtDecoder(Settings settings, Clock clock) {
        if (settings.publicKeyPath().isBlank() || settings.issuer().isBlank() || settings.audience().isBlank()) {
            throw new IllegalStateException("Patient JWT public key, issuer and audience are required.");
        }

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(readPublicKey(settings.publicKeyPath()))
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps,
                new JwtIssuerValidator(settings.issuer()), jwt -> validateClaims(jwt, settings.audience(), clock)));
        return decoder;
    }

    @Bean
    JwtDecoder patientServiceJwtDecoder(Settings settings, PatientServiceClientSettings service, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(readPublicKey(settings.publicKeyPath()))
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO); timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps, new JwtIssuerValidator(service.issuer()), jwt -> {
            var permissions = jwt.getClaimAsStringList("permissions");
            boolean valid = jwt.getAudience().contains(service.audience()) && "service".equals(jwt.getClaimAsString("token_use"))
                    && service.principalId().equals(jwt.getSubject()) && permissions != null
                    && permissions.contains("PATIENT_NOTIFICATION_EMAIL_READ");
            return valid ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid service token.", null));
        }));
        return decoder;
    }

    private static RSAPublicKey readPublicKey(String path) {
        String begin = "-----BEGIN PUBLIC KEY-----";
        String end = "-----END PUBLIC KEY-----";
        try {
            String pem = Files.readString(Path.of(path)).strip();
            if (pem.startsWith(begin) && pem.endsWith(end)) {
                byte[] encoded = Base64.getMimeDecoder().decode(pem.substring(begin.length(), pem.length() - end.length()));
                var key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encoded));
                if (key instanceof RSAPublicKey rsa && rsa.getModulus().bitLength() >= 2048) {
                    return rsa;
                }
            }
        } catch (java.io.IOException | java.security.GeneralSecurityException | IllegalArgumentException ignored) {
            // Keep filesystem and key details out of the startup error.
        }
        throw new IllegalStateException("Patient JWT requires an X.509 RSA public PEM of at least 2048 bits.");
    }

    private static OAuth2TokenValidatorResult validateClaims(Jwt jwt, String audience, Clock clock) {
        var now = clock.instant();
        var issued = jwt.getIssuedAt();
        var expires = jwt.getExpiresAt();
        var claims = jwt.getClaims();
        if (jwt.getAudience() != null && jwt.getAudience().contains(audience)
                && issued != null && !issued.isAfter(now)
                && expires != null && expires.isAfter(now) && expires.isAfter(issued)
                && Duration.between(issued, expires).compareTo(Duration.ofMinutes(15)) <= 0
                && "access".equals(claims.get("token_use"))
                && validUuid(claims.get("sub")) && validUuid(claims.get("jti")) && validUuid(claims.get("sid"))
                && strings(claims.get("roles")) && strings(claims.get("permissions"))) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid access token claims.", null));
    }

    private static boolean validUuid(Object claim) {
        if (claim instanceof String value && value.length() == 36) {
            try {
                return UUID.fromString(value).toString().equals(value);
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean strings(Object claim) {
        return claim instanceof Collection<?> values && values.stream().allMatch(String.class::isInstance);
    }
}
