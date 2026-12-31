package com.alergoassist.notification.infrastructure.adapter.in.rest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alergoassist.notification.application.NotificationApplicationService;
import com.alergoassist.notification.application.NotificationRepository;
import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;

class NotificationAuthorizationTests {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID NOTIFICATION_ID = UUID.randomUUID();

    @Test
    void recipientSubjectScopesReadEndpointsToTheAuthenticatedUser() {
        var notification = notification(OWNER);
        var service = new NotificationApplicationService(new Repository(notification), fixedClock());
        var controller = new NotificationController(service);

        assertDoesNotThrow(() -> controller.get(NOTIFICATION_ID, jwt(OWNER)));
        assertThrows(NotificationApplicationService.NotificationNotFound.class,
                () -> controller.get(NOTIFICATION_ID, jwt(OTHER)));
    }

    @Test
    void internalEndpointRequiresTheDedicatedPermission() {
        var service = new NotificationApplicationService(new Repository(null), fixedClock());
        var controller = new InternalNotificationController(service);
        var request = new NotificationDtos.CreateRequest("key", OWNER, "APPOINTMENT", NotificationChannel.IN_APP,
                "Title", "Body");

        assertThrows(AccessDeniedException.class, () -> controller.receive(request, jwt(OWNER)));
        assertDoesNotThrow(() -> controller.receive(request, jwtWithPermission(OWNER)));
    }

    @Test
    void reminderResponseExposesOnlyValidatedContext() {
        var valid = new Notification(NOTIFICATION_ID, OWNER, "AppointmentReminder", NotificationChannel.IN_APP,
                "Appointment reminder", "Your appointment reminder is due.", Instant.parse("2026-01-01T00:00:00Z"), null,
                "00000000-0000-4000-8000-000000000099|2026-01-02T13:00:00Z|24H|IN_APP");
        var response = NotificationDtos.NotificationResponse.from(valid);
        assertDoesNotThrow(() -> UUID.fromString(response.reminder().appointmentId().toString()));
        org.junit.jupiter.api.Assertions.assertEquals(Instant.parse("2026-01-02T13:00:00Z"), response.reminder().scheduledAt());
        org.junit.jupiter.api.Assertions.assertEquals("24H", response.reminder().slot());

        var malformed = new Notification(NOTIFICATION_ID, OWNER, "AppointmentReminder", NotificationChannel.IN_APP,
                "Title", "Body", Instant.parse("2026-01-01T00:00:00Z"), null, "not-a-reminder-key");
        org.junit.jupiter.api.Assertions.assertNull(NotificationDtos.NotificationResponse.from(malformed).reminder());
    }

    @Test
    void patientReferenceIsReturnedOnlyForPatientAssignedInApp() {
        var patient = UUID.randomUUID();
        var assigned = new Notification(NOTIFICATION_ID, OWNER, "PatientAssigned", NotificationChannel.IN_APP,
                "Nueva asignación", "Tienes una nueva asignación.", Instant.parse("2026-01-01T00:00:00Z"), null,
                "event-id", patient);
        var ordinary = new Notification(NOTIFICATION_ID, OWNER, "APPOINTMENT", NotificationChannel.IN_APP,
                "Title", "Body", Instant.parse("2026-01-01T00:00:00Z"), null, "ordinary", patient);

        org.junit.jupiter.api.Assertions.assertEquals(patient, NotificationDtos.NotificationResponse.from(assigned).patientId());
        org.junit.jupiter.api.Assertions.assertNull(NotificationDtos.NotificationResponse.from(ordinary).patientId());
    }

    private static Jwt jwt(UUID subject) {
        return Jwt.withTokenValue("synthetic-token").header("alg", "RS256").subject(subject.toString())
                .issuedAt(Instant.parse("2026-01-01T00:00:00Z")).expiresAt(Instant.parse("2026-01-01T00:10:00Z"))
                .claim("permissions", List.of()).build();
    }

    private static Jwt jwtWithPermission(UUID subject) {
        return Jwt.withTokenValue("synthetic-token").header("alg", "RS256").subject(subject.toString())
                .issuedAt(Instant.parse("2026-01-01T00:00:00Z")).expiresAt(Instant.parse("2026-01-01T00:10:00Z"))
                .claim("permissions", List.of("NOTIFICATION_EVENT_WRITE")).build();
    }

    private static Notification notification(UUID recipient) {
        return new Notification(NOTIFICATION_ID, recipient, "APPOINTMENT", NotificationChannel.IN_APP,
                "Title", "Body", Instant.parse("2026-01-01T00:00:00Z"), null, "key");
    }

    private static Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-01-01T00:01:00Z"), ZoneOffset.UTC);
    }

    private record Repository(Notification value) implements NotificationRepository {
        @Override public SaveResult saveIfAbsent(Notification notification) { return new SaveResult(notification, true); }
        @Override public Optional<Notification> find(UUID recipientId, UUID id) {
            return value != null && value.recipientId().equals(recipientId) && value.id().equals(id)
                    ? Optional.of(value) : Optional.empty();
        }
        @Override public NotificationPage findHistory(UUID recipientId, int size, String cursor) {
            return new NotificationPage(List.of(), null);
        }
        @Override public long countUnread(UUID recipientId) { return 0; }
        @Override public boolean markRead(UUID recipientId, UUID id) { return false; }
        @Override public int markAllRead(UUID recipientId) { return 0; }
    }
}
