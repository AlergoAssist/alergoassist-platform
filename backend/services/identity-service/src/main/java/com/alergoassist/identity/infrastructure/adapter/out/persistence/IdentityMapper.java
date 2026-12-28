package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

final class IdentityMapper {
    private IdentityMapper() {}

    static User user(UserRow row, Set<String> roles) {
        return new User(row.id, row.firstName, row.lastName, row.email, row.username, row.passwordHash,
                AuthProvider.valueOf(row.authProvider), row.externalId, UserStatus.valueOf(row.status),
                row.lastLoginAt, row.createdAt, row.updatedAt, roles);
    }

    static UserRow newUser(UUID id, Profile profile, AuthProvider provider, String hash, String externalId, Instant now) {
        UserRow row = new UserRow();
        row.id = id;
        row.passwordHash = hash;
        row.authProvider = provider.name();
        row.externalId = externalId;
        row.status = UserStatus.ACTIVE.name();
        row.createdAt = now;
        updateProfile(row, profile, now);
        return row;
    }

    static void updateProfile(UserRow row, Profile profile, Instant now) {
        row.firstName = profile.firstName();
        row.lastName = profile.lastName();
        row.email = profile.email();
        row.username = profile.username();
        row.updatedAt = now;
    }

    static Role role(RoleRow row) {
        return new Role(row.id, row.name, row.description,
                row.permissions.stream().map(permission -> permission.code).collect(Collectors.toSet()));
    }

    static Permission permission(PermissionRow row) {
        return new Permission(row.id, row.code, row.description);
    }

    static Session session(SessionRow row) {
        return new Session(row.id, row.userId, row.refreshTokenHash, Session.Transport.valueOf(row.transport),
                row.createdAt, row.expiresAt, row.lastUsedAt, row.revokedAt);
    }

    static SessionRow sessionRow(Session session) {
        SessionRow row = new SessionRow();
        row.id = session.id();
        row.userId = session.userId();
        row.refreshTokenHash = session.refreshHash();
        row.transport = session.transport().name();
        row.createdAt = session.createdAt();
        row.expiresAt = session.expiresAt();
        row.lastUsedAt = session.lastUsedAt();
        row.revokedAt = session.revokedAt();
        return row;
    }
}
