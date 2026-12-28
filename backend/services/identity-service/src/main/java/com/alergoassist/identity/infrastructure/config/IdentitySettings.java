package com.alergoassist.identity.infrastructure.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity.security")
public record IdentitySettings(@NotBlank String issuer, @NotBlank String audience,
                               String privateKeyPath, String publicKeyPath,
                               List<String> allowedOrigins, boolean allowInsecureLocalHttp,
                               boolean allowAcademicHttpOrigin,
                               @Min(1) @Max(10000) int rateLimitRequests,
                               @Min(1) @Max(100000) int rateLimitClients,
                               Duration rateLimitWindow, boolean swaggerEnabled) {
    public IdentitySettings {
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        for (String origin : allowedOrigins) {
            URI uri = URI.create(origin);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                    || uri.getFragment() != null || !uri.getPath().isEmpty()
                    || !List.of("https", "http").contains(uri.getScheme())) {
                throw new IllegalArgumentException("CORS requires explicit HTTP(S) origins.");
            }
        }
        if (rateLimitWindow == null || rateLimitWindow.compareTo(Duration.ofSeconds(1)) < 0
                || rateLimitWindow.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Authentication rate limit window must be between 1 second and 1 hour.");
        }
    }
}
