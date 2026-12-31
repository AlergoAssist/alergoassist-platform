package com.alergoassist.identity.infrastructure.config;

import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("identity.service-client")
public record ServiceClientSettings(String clientId, String clientSecret, String principalId, String audience) {
    public ServiceClientSettings {
        clientId = value(clientId);
        clientSecret = value(clientSecret);
        principalId = value(principalId);
        audience = value(audience);
    }

    public boolean enabled() {
        try {
            UUID.fromString(principalId);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return !clientId.isBlank() && !clientSecret.isBlank() && !audience.isBlank();
    }

    private static String value(String value) {
        return value == null ? "" : value.strip();
    }
}
