package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.application.port.out.Credentials;
import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.alergoassist.identity.application.port.out.SessionStore;
import com.alergoassist.identity.application.port.out.TokenIssuer;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason.*;
import static com.alergoassist.identity.domain.model.AuditEventType.*;
import static com.alergoassist.identity.domain.model.Session.Transport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthenticationServiceTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final UUID userId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final RequestInfo request = new RequestInfo(UUID.randomUUID(), null);

    @Mock UserStore users;
    @Mock SessionStore sessions;
    @Mock AuthorizationStore authorization;
    @Mock Credentials credentials;
    @Mock DirectoryAuthentication directory;
    @Mock TokenIssuer tokens;
    @Mock IdentityAudit audit;
    @Mock SecurityRejectionAudit rejections;
    @Mock SessionLifecycle lifecycle;

    @Test
    void inactiveAccountUsesGenericFailureAndCreatesNoSession() {
        when(users.findLogin("doctor")).thenReturn(Optional.of(userId));
        when(users.lockUser(userId)).thenReturn(Optional.of(directoryUser(UserStatus.INACTIVE)));

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().login(" DOCTOR ", "unused", NATIVE, request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(IdentityException.Kind.UNAUTHENTICATED));
        verify(credentials).matches(null, "unused");
        verify(rejections).record(INVALID_LOGIN, null, "authentication", null, request);
        verifyNoInteractions(directory, sessions, tokens);
    }

    @Test
    void unknownApplicationUserIsNeverLookedUpOrAutomaticallyRegistered() {
        assertLoginRejected(service());
        verify(credentials).matches(null, "sample-password");
        verifyNoInteractions(directory);
    }

    @Test
    void successfulDirectoryLoginUsesApplicationPermissionsAndExistingSessionAndAudit() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubLoginUser(user);
        when(directory.authenticate(user.externalId(), "sample-password")).thenReturn(true);
        Set<String> permissions = Set.of("PATIENT_READ");
        stubTokenIssue(user, permissions);

        var result = service().login("doctor", "sample-password", NATIVE, request);

        assertThat(result.accessToken()).isEqualTo("access-token");
        assertThat(result.refreshToken()).isEqualTo("new-refresh");
        var session = org.mockito.ArgumentCaptor.forClass(Session.class);
        verify(sessions).insertSession(session.capture());
        assertThat(session.getValue().userId()).isEqualTo(userId);
        assertThat(session.getValue().refreshHash()).isEqualTo("new-hash");
        verify(users).updateLastLogin(userId, NOW);
        verify(audit).record(LOGIN_SUCCESS, userId, "session", session.getValue().id(), "Login succeeded", request);
        verify(tokens).issue(user, session.getValue(), permissions, NOW);
        verifyNoInteractions(credentials, rejections);
    }

    @Test
    void localLoginUsesLocalCredentialsEvenWithDirectoryEnabled() {
        User user = user(UserStatus.ACTIVE);
        stubLoginUser(user);
        when(credentials.matches(user, "sample-password")).thenReturn(true);
        stubTokenIssue(user, Set.of("PATIENT_READ"));

        assertThat(service().login("doctor", "sample-password", NATIVE, request).accessToken()).isEqualTo("access-token");
        verifyNoInteractions(directory);
    }

    @Test
    void rejectedDirectoryCredentialsNeverFallBackToLocal() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubLoginUser(user);
        assertLoginRejected(service());
        verify(directory).authenticate(user.externalId(), "sample-password");
        verifyNoInteractions(credentials);
    }

    @Test
    void directoryOutageFailsClosedAndIsAudited() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubLoginUser(user);
        when(directory.authenticate(user.externalId(), "sample-password"))
                .thenThrow(new DirectoryAuthentication.Unavailable());
        assertLoginRejected(service());
        verifyNoInteractions(credentials);
    }

    @Test
    void disabledIntegrationRejectsDirectoryLoginWithoutFallback() {
        stubLoginUser(directoryUser(UserStatus.ACTIVE));
        assertLoginRejected(service(Optional.empty()));
        verifyNoInteractions(directory, credentials);
    }

    @Test
    void inactiveDirectoryIdentityRevokesSessionWithoutRotating() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubRefresh(user);

        assertRefreshRejected(service());
        verify(directory).isActive(user.externalId());
        verify(lifecycle).revoke(userId, sessionId, userId, NOW, "Directory account inactive or missing", request);
    }

    @Test
    void unavailableDirectoryDoesNotConsumeRefreshToken() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubRefresh(user);
        when(directory.isActive(user.externalId())).thenThrow(new DirectoryAuthentication.Unavailable());

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().refresh("current", WEB, request))
                .satisfies(error -> assertThat(error.kind())
                        .isEqualTo(IdentityException.Kind.DIRECTORY_UNAVAILABLE));
        verify(sessions, never()).rotateSession(any(), anyString(), any());
        verify(tokens, never()).newRefreshToken();
        verify(rejections, never()).record(any(), any(), any(), any(), any());
        verifyNoInteractions(lifecycle);
    }

    @Test
    void disabledDirectoryDoesNotConsumeRefreshToken() {
        stubRefresh(directoryUser(UserStatus.ACTIVE));

        assertRefreshRejected(service(Optional.empty()));
        verifyNoInteractions(directory, lifecycle);
    }

    @Test
    void activeDirectoryIdentityCanRotateAndAuditsRefresh() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubRefresh(user);
        when(directory.isActive(user.externalId())).thenReturn(true);
        stubTokenIssue(user, Set.of("PATIENT_READ"));

        assertThat(service().refresh("current", WEB, request).refreshToken()).isEqualTo("new-refresh");
        var order = inOrder(directory, sessions, audit);
        order.verify(directory).isActive(user.externalId());
        order.verify(sessions).rotateSession(session(), "new-hash", NOW);
        order.verify(audit).record(TOKEN_REFRESHED, userId, "session", sessionId, "Refresh token rotated", request);
    }

    @Test
    void directoryLookupCannotExtendAnExpiringSession() {
        User user = directoryUser(UserStatus.ACTIVE);
        stubRefresh(user);
        when(directory.isActive(user.externalId())).thenReturn(true);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, session().expiresAt());
        var service = new AuthenticationService(users, sessions, authorization, credentials, tokens, audit, rejections,
                lifecycle, clock, Optional.of(directory));

        assertRefreshRejected(service);
        verifyNoInteractions(lifecycle);
    }

    private void assertLoginRejected(AuthenticationService service) {
        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service.login("doctor", "sample-password", NATIVE, request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(IdentityException.Kind.UNAUTHENTICATED));
        verify(rejections).record(INVALID_LOGIN, null, "authentication", null, request);
        verifyNoInteractions(sessions, tokens, audit);
    }

    private void assertRefreshRejected(AuthenticationService service) {
        assertThatExceptionOfType(IdentityException.class).isThrownBy(() -> service.refresh("current", WEB, request));
        verify(rejections).record(INVALID_REFRESH, null, "authentication", null, request);
        verify(sessions, never()).rotateSession(any(), anyString(), any());
    }

    private void stubLoginUser(User user) {
        when(users.findLogin("doctor")).thenReturn(Optional.of(userId));
        when(users.lockUser(userId)).thenReturn(Optional.of(user));
    }

    private void stubRefresh(User user) {
        when(tokens.hashRefreshToken("current")).thenReturn("current-hash");
        when(sessions.findSessionByRefreshHash("current-hash"))
                .thenReturn(Optional.of(new SessionStore.RefreshMatch(sessionId, userId)));
        when(users.lockUser(userId)).thenReturn(Optional.of(user));
        when(sessions.findSession(sessionId)).thenReturn(Optional.of(session()));
    }

    private void stubTokenIssue(User user, Set<String> permissions) {
        when(tokens.newRefreshToken()).thenReturn("new-refresh");
        when(tokens.hashRefreshToken("new-refresh")).thenReturn("new-hash");
        when(authorization.permissionsFor(userId)).thenReturn(permissions);
        when(tokens.issue(eq(user), any(Session.class), eq(permissions), eq(NOW)))
                .thenReturn(new TokenIssuer.AccessToken("access-token", NOW.plusSeconds(60)));
    }

    @Test
    void replayRevokesTheSessionAfterTakingTheUserLock() {
        when(tokens.hashRefreshToken("consumed")).thenReturn("old-hash");
        when(sessions.findSessionByRefreshHash("old-hash"))
                .thenReturn(Optional.of(new SessionStore.RefreshMatch(sessionId, userId)));
        when(users.lockUser(userId)).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        when(sessions.findSession(sessionId)).thenReturn(Optional.of(session()));

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().refresh("consumed", WEB, request));

        var order = inOrder(sessions, users, lifecycle, audit);
        order.verify(sessions).findSessionByRefreshHash("old-hash");
        order.verify(users).lockUser(userId);
        order.verify(sessions).findSession(sessionId);
        order.verify(lifecycle).revoke(userId, sessionId, userId, NOW, "Refresh token reuse", request);
        order.verify(audit).record(ACCESS_DENIED, userId, "session", sessionId, "Refresh token reuse", request);
        verify(sessions, never()).rotateSession(any(), anyString(), any());
    }

    @Test
    void wrongTransportCannotRotateOrRevokeTheSession() {
        when(tokens.hashRefreshToken("credential")).thenReturn("current-hash");
        when(sessions.findSessionByRefreshHash("current-hash"))
                .thenReturn(Optional.of(new SessionStore.RefreshMatch(sessionId, userId)));
        when(users.lockUser(userId)).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        when(sessions.findSession(sessionId)).thenReturn(Optional.of(session()));

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().refresh("credential", NATIVE, request));

        verify(rejections).record(INVALID_REFRESH, null, "authentication", null, request);
        verify(sessions, never()).rotateSession(any(), anyString(), any());
        verifyNoInteractions(lifecycle);
    }

    private AuthenticationService service() {
        return service(Optional.of(directory));
    }

    private AuthenticationService service(Optional<DirectoryAuthentication> adapter) {
        return new AuthenticationService(users, sessions, authorization, credentials, tokens, audit, rejections,
                lifecycle, Clock.fixed(NOW, ZoneOffset.UTC), adapter);
    }

    private User user(UserStatus status) {
        return new User(userId, "Test", "Doctor", "doctor@example.test", "doctor", "hash",
                AuthProvider.LOCAL, null, status, null, NOW, NOW, Set.of("DOCTOR"));
    }

    private User directoryUser(UserStatus status) {
        return new User(userId, "Test", "Doctor", "doctor@example.test", "doctor", null,
                AuthProvider.ACTIVE_DIRECTORY, UUID.randomUUID().toString(), status, null, NOW, NOW, Set.of("DOCTOR"));
    }

    private Session session() {
        return new Session(sessionId, userId, "current-hash", WEB, NOW.minusSeconds(10),
                NOW.plusSeconds(100), NOW.minusSeconds(10), null);
    }
}
