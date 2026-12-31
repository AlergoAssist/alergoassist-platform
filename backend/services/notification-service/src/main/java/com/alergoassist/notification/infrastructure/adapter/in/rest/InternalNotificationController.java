package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.application.NotificationApplicationService;
import jakarta.validation.Valid;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/notifications/events")
public class InternalNotificationController {
    private final NotificationApplicationService service;
    public InternalNotificationController(NotificationApplicationService service) { this.service = service; }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    NotificationDtos.NotificationResponse receive(@Valid @RequestBody NotificationDtos.CreateRequest request,
                                                   @AuthenticationPrincipal Jwt jwt) {
        var permissions = jwt.getClaimAsStringList("permissions");
        if (permissions == null || !Set.copyOf(permissions).contains("NOTIFICATION_EVENT_WRITE")) {
            throw new AccessDeniedException("Internal notification permission required.");
        }
        var result = "PatientAssigned".equals(request.type()) && request.channel() == com.alergoassist.notification.domain.NotificationChannel.IN_APP
                ? service.receiveWithOperationalFanout(request.idempotencyKey(), request.recipientId(), request.type(), request.title(), request.body(), request.patientId())
                : service.receive(request.idempotencyKey(), request.recipientId(), request.type(), request.channel(), request.title(), request.body());
        return NotificationDtos.NotificationResponse.from(result.notification());
    }
}
