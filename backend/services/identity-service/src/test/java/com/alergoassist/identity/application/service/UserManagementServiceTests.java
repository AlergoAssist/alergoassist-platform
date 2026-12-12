package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.Actor;
import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.application.port.out.Credentials;
import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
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

import static com.alergoassist.identity.domain.exception.IdentityException.Kind.*;
import static com.alergoassist.identity.domain.model.AuditEventType.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserManagementServiceTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final Actor actor = new Actor(UUID.randomUUID(), UUID.randomUUID(), Set.of("ROLE_ASSIGN"));
    private final RequestInfo request = new RequestInfo(UUID.randomUUID(), null);
    private final User administrator = new User(actor.userId(), "Test", "Administrator", "admin@example.test",
            "admin", "hash", AuthProvider.LOCAL, null, UserStatus.ACTIVE, null, NOW, NOW, Set.of("ADMIN", "DOCTOR"));

    @Mock UserStore users;
    @Mock AuthorizationStore authorization;
    @Mock Credentials credentials;
    @Mock DirectoryAuthentication directory;
    @Mock IdentityAudit audit;
    @Mock SecurityRejectionAudit rejections;
    @Mock SessionLifecycle lifecycle;

    @Test
    void roleAssignmentRequiresAStillGrantedDatabasePermission() {
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        when(authorization.permissionsFor(actor.userId())).thenReturn(Set.of());

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().changeRoles(actor, UUID.randomUUID(), Set.of("ADMIN"), request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(FORBIDDEN));

        var order = inOrder(users, lifecycle, authorization);
        order.verify(users).lockAdministration();
        order.verify(users).lockUser(actor.userId());
        order.verify(lifecycle).requireLiveSession(actor, administrator, NOW);
        order.verify(authorization).permissionsFor(actor.userId());
        verify(users, never()).replaceRoles(any(), anySet(), any());
    }

    @Test
    void lastAdministratorCannotRemoveTheirAdminRole() {
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        when(authorization.permissionsFor(actor.userId())).thenReturn(actor.permissions());
        when(authorization.rolesExist(Set.of("DOCTOR"))).thenReturn(true);
        when(users.countAdministrators()).thenReturn(1L);

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().changeRoles(actor, actor.userId(), Set.of("DOCTOR"), request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(CONFLICT));
        verify(users, never()).replaceRoles(any(), anySet(), any());
    }

    @Test
    void passwordChangeStoresTheHashAndRevokesAllSessions() {
        String replacement = UUID.randomUUID().toString();
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        when(credentials.matches(administrator, "current")).thenReturn(true);
        when(credentials.encode(replacement)).thenReturn("replacement-hash");

        service().changePassword(actor, "current", replacement, request);

        var order = inOrder(users, lifecycle, audit);
        order.verify(users).lockUser(actor.userId());
        order.verify(lifecycle).requireLiveSession(actor, administrator, NOW);
        order.verify(users).updatePassword(actor.userId(), "replacement-hash", NOW);
        order.verify(lifecycle).revoke(actor.userId(), null, actor.userId(), NOW, "Password changed", request);
        order.verify(audit).record(PASSWORD_CHANGED, actor.userId(), "user", actor.userId(), "Password changed", request);
    }

    @Test
    void explicitProvisioningLinksResolvedGuidAndPreservesRolesWithoutEncodingPassword() {
        var administratorActor = new Actor(actor.userId(), actor.sessionId(), Set.of("USER_CREATE", "ROLE_ASSIGN"));
        var profile = new Profile("Sample", "Nurse", "sample@example.test", "clinic-nurse");
        UUID guid = UUID.randomUUID();
        Set<String> roles = Set.of("NURSE");
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        when(authorization.permissionsFor(actor.userId())).thenReturn(administratorActor.permissions());
        when(authorization.rolesExist(roles)).thenReturn(true);
        when(directory.findActiveIdentity("nurse@example.test")).thenReturn(Optional.of(guid));
        when(users.findUser(any())).thenAnswer(invocation -> Optional.of(new User(invocation.getArgument(0),
                profile.firstName(), profile.lastName(), profile.email(), profile.username(), null,
                AuthProvider.ACTIVE_DIRECTORY, guid.toString(), UserStatus.ACTIVE, null, NOW, NOW, roles)));

        User created = service().createDirectory(administratorActor, profile, "nurse@example.test", roles, request);

        verify(users).insertDirectoryUser(created.id(), profile, guid, NOW);
        verify(users).replaceRoles(created.id(), roles, NOW);
        verify(audit).record(USER_CREATED, actor.userId(), "user", created.id(), "Directory user created", request);
        verify(audit).record(ROLE_ASSIGNED, actor.userId(), "user", created.id(), "NURSE", request);
        assertThat(created.passwordHash()).isNull();
        verifyNoInteractions(credentials);
    }

    @Test
    void provisioningWithoutBothPermissionsNeverSearchesDirectory() {
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        var profile = new Profile("Sample", "Nurse", "sample@example.test", "clinic-nurse");

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().createDirectory(actor, profile, "nurse", Set.of("NURSE"), request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(FORBIDDEN));
        verifyNoInteractions(directory, credentials, audit);
        verify(users, never()).insertDirectoryUser(any(), any(), any(), any());
    }

    @Test
    void localAdministratorIsRetainedEvenWhenASecondDirectoryAdminExists() {
        when(users.lockUser(actor.userId())).thenReturn(Optional.of(administrator));
        when(authorization.permissionsFor(actor.userId())).thenReturn(actor.permissions());
        when(authorization.rolesExist(Set.of("DOCTOR"))).thenReturn(true);
        when(users.countAdministrators()).thenReturn(2L);
        when(users.countLocalAdministrators()).thenReturn(1L);

        assertThatExceptionOfType(IdentityException.class)
                .isThrownBy(() -> service().changeRoles(actor, actor.userId(), Set.of("DOCTOR"), request))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(CONFLICT));
        verify(users, never()).replaceRoles(any(), anySet(), any());
    }

    private UserManagementService service() {
        return new UserManagementService(users, authorization, credentials, audit, rejections, lifecycle,
                Clock.fixed(NOW, ZoneOffset.UTC), Optional.of(directory));
    }
}
