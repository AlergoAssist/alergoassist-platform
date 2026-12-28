package com.alergoassist.identity;

import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import com.alergoassist.identity.infrastructure.adapter.out.security.ArgonCredentials;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentityDomainTests {
    @Test
    void requiresRolesForActiveUsersAndNormalizesIdentifiers() {
        assertThat(User.normalize("  User@EXAMPLE.TEST  ")).isEqualTo("user@example.test");
        assertThatThrownBy(() -> User.requireRoles(UserStatus.ACTIVE, Set.of()))
                .isInstanceOf(IdentityException.class);
        User.requireRoles(UserStatus.INACTIVE, Set.of());
    }

    @Test
    void sessionExpiresAtItsAbsoluteDeadlineAndRevocationTakesEffectImmediately() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        Instant expiry = now.plus(Session.MAX_DURATION);
        Session session = new Session(UUID.randomUUID(), UUID.randomUUID(), "hash",
                Session.Transport.WEB, now, expiry, now, null);
        assertThat(session.activeAt(expiry.minusSeconds(1))).isTrue();
        assertThat(session.activeAt(expiry)).isFalse();
        Session revoked = new Session(session.id(), session.userId(), session.refreshHash(), session.transport(),
                now, expiry, now, now.plusSeconds(1));
        assertThat(revoked.activeAt(now.plusSeconds(1))).isFalse();
    }

    @Test
    void localPasswordsUseArgon2idAndDirectoryAccountsNeverFallBack() {
        String password = UUID.randomUUID().toString();
        ArgonCredentials credentials = new ArgonCredentials();
        String hash = credentials.encode(password);
        assertThat(hash).startsWith("$argon2id$").doesNotContain(password);
        assertThat(credentials.matches(user(AuthProvider.LOCAL, hash), password)).isTrue();
        assertThat(credentials.matches(user(AuthProvider.LOCAL, hash), "incorrect")).isFalse();

        User linked = user(AuthProvider.ACTIVE_DIRECTORY, null);
        assertThat(credentials.matches(linked, password)).isFalse();
    }

    private User user(AuthProvider provider, String hash) {
        Instant now = Instant.now();
        return new User(UUID.randomUUID(), "Sample", "Account", "sample@example.test", "sample",
                hash, provider, provider == AuthProvider.ACTIVE_DIRECTORY ? UUID.randomUUID().toString() : null,
                UserStatus.ACTIVE, null, now, now, Set.of("DOCTOR"));
    }
}
