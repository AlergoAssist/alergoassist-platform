package com.alergoassist.identity.domain.model;

import com.alergoassist.identity.domain.exception.IdentityException;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public record User(UUID id, String firstName, String lastName, String email, String username,
                   String passwordHash, AuthProvider provider, String externalId, UserStatus status,
                   Instant lastLoginAt, Instant createdAt, Instant updatedAt, Set<String> roles) {
    public User {
        roles = Set.copyOf(roles);
        requireRoles(status, roles);
        boolean local = provider == AuthProvider.LOCAL && passwordHash != null && externalId == null;
        boolean directory = provider == AuthProvider.ACTIVE_DIRECTORY && passwordHash == null && externalId != null;
        if (!local && !directory) {
            throw new IllegalArgumentException("Invalid credential provider configuration.");
        }
    }

    public boolean active() {
        return status == UserStatus.ACTIVE;
    }

    public static String normalize(String identifier) {
        return identifier.strip().toLowerCase(Locale.ROOT);
    }

    public static void requireRoles(UserStatus status, Set<String> roles) {
        if (status == UserStatus.ACTIVE && roles.isEmpty()) {
            throw IdentityException.conflict("An active user requires at least one role.");
        }
    }

    @Override
    public String toString() {
        return "User[id=" + id + ", status=" + status + "]";
    }
}
