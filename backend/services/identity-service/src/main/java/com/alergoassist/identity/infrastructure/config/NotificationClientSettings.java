package com.alergoassist.identity.infrastructure.config;

import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("identity.notification-client")
public record NotificationClientSettings(String clientId, String clientSecret, String principalId, String audience,
                                         String staffAudience) {
    public NotificationClientSettings {
        clientId = value(clientId); clientSecret = value(clientSecret); principalId = value(principalId); audience = value(audience);
        staffAudience = value(staffAudience);
    }
    public boolean enabled() {
        try { UUID.fromString(principalId); } catch (IllegalArgumentException e) { return false; }
        return !clientId.isBlank() && !clientSecret.isBlank() && !audience.isBlank() && !staffAudience.isBlank();
    }
    private static String value(String value) { return value == null ? "" : value.strip(); }
}
