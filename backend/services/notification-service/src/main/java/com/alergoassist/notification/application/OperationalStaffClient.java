package com.alergoassist.notification.application;

import com.alergoassist.notification.infrastructure.config.NotificationSettings;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OperationalStaffClient {
    private final NotificationSettings.Contact settings;
    private final RestClient http;

    public OperationalStaffClient(NotificationSettings settings, RestClient.Builder builder) {
        this.settings = settings.contact();
        this.http = builder.build();
    }

    public List<UUID> activeRecipients() {
        if (!settings.enabled() || settings.identityBaseUrl().isBlank()) throw new StaffDirectoryUnavailableException();
        var token = http.post().uri(settings.identityBaseUrl() + "/internal/v1/auth/service-token/notification-staff")
                .header("X-Service-Client-Id", settings.clientId())
                .header("X-Service-Client-Secret", settings.clientSecret())
                .retrieve().body(Token.class);
        if (token == null || token.accessToken() == null || token.accessToken().isBlank()) throw new StaffDirectoryUnavailableException();
        var response = http.get().uri(settings.identityBaseUrl() + "/internal/v1/users/notification-staff")
                .header("Authorization", "Bearer " + token.accessToken())
                .accept(MediaType.APPLICATION_JSON).retrieve().body(Recipients.class);
        if (response == null || response.recipientIds() == null) throw new StaffDirectoryUnavailableException();
        return response.recipientIds().stream().distinct().toList();
    }

    record Token(String accessToken) { }
    record Recipients(List<UUID> recipientIds) { }
    public static final class StaffDirectoryUnavailableException extends RuntimeException { }
}
