package com.alergoassist.notification.application;

import com.alergoassist.notification.infrastructure.config.NotificationSettings;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Component
public class PatientEmailClient {
    private final NotificationSettings.Contact settings;
    private final RestClient http;
    public PatientEmailClient(NotificationSettings settings, RestClient.Builder builder) {
        this.settings = settings.contact(); this.http = builder.build();
    }
    public String email(UUID patientId) {
        if (!settings.enabled() || settings.patientBaseUrl().isBlank() || settings.identityBaseUrl().isBlank()) return null;
        Token token;
        try {
            token = http.post().uri(settings.identityBaseUrl() + "/internal/v1/auth/service-token/notification-contact")
                    .header("X-Service-Client-Id", settings.clientId()).header("X-Service-Client-Secret", settings.clientSecret())
                    .retrieve().body(Token.class);
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden failure) {
            return null;
        }
        if (token == null || token.accessToken() == null) return null;
        Email response;
        try {
            response = http.get().uri(settings.patientBaseUrl() + "/internal/v1/notifications/patients/" + patientId + "/email")
                    .header("Authorization", "Bearer " + token.accessToken()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(Email.class);
        } catch (HttpClientErrorException.NotFound | HttpClientErrorException.Unauthorized
                 | HttpClientErrorException.Forbidden failure) {
            return null;
        }
        return response == null ? null : response.email();
    }
    record Token(String accessToken) { }
    record Email(String email) { }
}
