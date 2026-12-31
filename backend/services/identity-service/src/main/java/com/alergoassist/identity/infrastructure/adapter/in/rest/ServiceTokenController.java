package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.infrastructure.adapter.out.security.JwtTokens;
import com.alergoassist.identity.infrastructure.config.ServiceClientSettings;
import com.alergoassist.identity.infrastructure.config.NotificationClientSettings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/v1/auth/service-token")
public class ServiceTokenController {
    private static final String CLIENT_ID = "X-Service-Client-Id";
    private static final String CLIENT_SECRET = "X-Service-Client-Secret";
    private final ServiceClientSettings settings;
    private final NotificationClientSettings notification;
    private final JwtTokens tokens;
    private final Clock clock;

    @Autowired
    public ServiceTokenController(ServiceClientSettings settings, NotificationClientSettings notification, JwtTokens tokens, Clock clock) {
        this.settings = settings;
        this.notification = notification;
        this.tokens = tokens;
        this.clock = clock;
    }

    public ServiceTokenController(ServiceClientSettings settings, JwtTokens tokens, Clock clock) {
        this(settings, new NotificationClientSettings("", "", "", "", ""), tokens, clock);
    }

    @PostMapping("/notification-contact")
    ServiceTokenResponse notification(@RequestHeader(value = CLIENT_ID, required = false) String clientId,
                                      @RequestHeader(value = CLIENT_SECRET, required = false) String clientSecret) {
        if (!notification.enabled() || !matches(clientId, notification.clientId()) || !matches(clientSecret, notification.clientSecret()))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid service credentials.");
        var token = tokens.issueServiceToken(notification.principalId(), notification.audience(),
                "PATIENT_NOTIFICATION_EMAIL_READ", clock.instant());
        return new ServiceTokenResponse(token.value(), token.expiresAt());
    }

    @PostMapping("/notification-staff")
    ServiceTokenResponse notificationStaff(@RequestHeader(value = CLIENT_ID, required = false) String clientId,
                                           @RequestHeader(value = CLIENT_SECRET, required = false) String clientSecret) {
        if (!notification.enabled() || !matches(clientId, notification.clientId()) || !matches(clientSecret, notification.clientSecret()))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid service credentials.");
        var token = tokens.issueServiceToken(notification.principalId(), notification.staffAudience(),
                "NOTIFICATION_STAFF_READ", clock.instant());
        return new ServiceTokenResponse(token.value(), token.expiresAt());
    }

    @PostMapping
    ServiceTokenResponse issue(@RequestHeader(value = CLIENT_ID, required = false) String clientId,
                               @RequestHeader(value = CLIENT_SECRET, required = false) String clientSecret) {
        if (!settings.enabled() || !matches(clientId, settings.clientId()) || !matches(clientSecret, settings.clientSecret())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid service credentials.");
        }
        var token = tokens.issueServiceToken(settings.principalId(), settings.audience(), clock.instant());
        return new ServiceTokenResponse(token.value(), token.expiresAt());
    }

    private boolean matches(String supplied, String expected) {
        if (supplied == null || expected.isBlank()) return false;
        return MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }

    record ServiceTokenResponse(String accessToken, java.time.Instant expiresAt) { }
}
