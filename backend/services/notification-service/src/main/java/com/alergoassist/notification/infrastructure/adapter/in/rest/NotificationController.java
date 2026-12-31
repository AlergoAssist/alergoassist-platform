package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.application.NotificationApplicationService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private final NotificationApplicationService service;
    public NotificationController(NotificationApplicationService service) { this.service = service; }

    @GetMapping
    NotificationDtos.PageResponse history(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "20") int size,
                                          @RequestParam(required = false) String cursor) {
        var page = service.history(actor(jwt), size, cursor);
        return new NotificationDtos.PageResponse(page.items().stream().map(NotificationDtos.NotificationResponse::from).toList(), page.nextCursor());
    }

    @GetMapping("/unread-count")
    NotificationDtos.CountResponse unread(@AuthenticationPrincipal Jwt jwt) { return new NotificationDtos.CountResponse(service.unreadCount(actor(jwt))); }

    @GetMapping("/{id}")
    NotificationDtos.NotificationResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return NotificationDtos.NotificationResponse.from(service.get(actor(jwt), id)); }

    @PatchMapping("/{id}/read")
    NotificationDtos.NotificationResponse read(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return NotificationDtos.NotificationResponse.from(service.markRead(actor(jwt), id)); }

    @PatchMapping("/read-all")
    NotificationDtos.UpdatedCountResponse readAll(@AuthenticationPrincipal Jwt jwt) { return new NotificationDtos.UpdatedCountResponse(service.markAllRead(actor(jwt))); }

    private UUID actor(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
}
