package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.Actor;
import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.in.UserManagementUseCase;
import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.application.port.out.Credentials;
import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.alergoassist.identity.domain.model.AuditEventType.*;

@Service
@Transactional
public class UserManagementService implements UserManagementUseCase {
    private static final String ADMIN = "ADMIN";

    private final UserStore users;
    private final AuthorizationStore authorization;
    private final Credentials credentials;
    private final Optional<DirectoryAuthentication> directory;
    private final IdentityAudit audit;
    private final SecurityRejectionAudit rejections;
    private final SessionLifecycle lifecycle;
    private final Clock clock;

    public UserManagementService(UserStore users, AuthorizationStore authorization, Credentials credentials,
                                 IdentityAudit audit, SecurityRejectionAudit rejections,
                                 SessionLifecycle lifecycle, Clock clock, Optional<DirectoryAuthentication> directory) {
        this.users = users;
        this.authorization = authorization;
        this.credentials = credentials;
        this.directory = directory;
        this.audit = audit;
        this.rejections = rejections;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    @Override
    public User create(Actor actor, Profile profile, String password, Set<String> roles, RequestInfo request) {
        users.lockAdministration();
        requireAdministrator(actor, "USER_CREATE", "ROLE_ASSIGN");
        return createLocal(profile, password, roles, actor.userId(), request);
    }

    @Override
    public User createDirectory(Actor actor, Profile profile, String directoryAccount, Set<String> roles,
                                RequestInfo request) {
        users.lockAdministration();
        requireAdministrator(actor, "USER_CREATE", "ROLE_ASSIGN");
        requireKnownRoles(roles);
        User.requireRoles(UserStatus.ACTIVE, roles);
        Profile normalizedProfile = normalized(profile);
        UUID objectGuid = resolveDirectoryIdentity(directoryAccount);
        UUID id = UUID.randomUUID();
        Instant now = now();
        users.insertDirectoryUser(id, normalizedProfile, objectGuid, now);
        return finishCreation(id, roles, now, actor.userId(), "Directory user created", request);
    }

    private UUID resolveDirectoryIdentity(String account) {
        if (account == null || account.isBlank() || account.length() > 254) {
            throw IdentityException.invalid("Invalid directory account name.");
        }
        DirectoryAuthentication adapter = directory.orElseThrow(IdentityException::directoryUnavailable);
        try {
            return adapter.findActiveIdentity(account.strip())
                    .orElseThrow(() -> IdentityException.invalid("No eligible directory account matches the supplied name."));
        } catch (DirectoryAuthentication.Unavailable exception) {
            throw IdentityException.directoryUnavailable();
        }
    }

    @Override
    public boolean bootstrap(Profile profile, String password, RequestInfo request) {
        users.lockAdministration();
        if (users.hasUsers()) {
            return false;
        }
        createLocal(profile, password, Set.of(ADMIN), null, request);
        return true;
    }

    private User createLocal(Profile profile, String password, Set<String> roles, UUID actorId, RequestInfo request) {
        requireKnownRoles(roles);
        User.requireRoles(UserStatus.ACTIVE, roles);
        requireStrongPassword(password);
        UUID id = UUID.randomUUID();
        Instant now = now();
        users.insertUser(id, normalized(profile), credentials.encode(password), now);
        return finishCreation(id, roles, now, actorId, "User created", request);
    }

    private User finishCreation(UUID id, Set<String> roles, Instant now, UUID actorId, String message,
                                RequestInfo request) {
        users.replaceRoles(id, roles, now);
        audit.record(USER_CREATED, actorId, "user", id, message, request);
        roles.forEach(role -> audit.record(ROLE_ASSIGNED, actorId, "user", id, role, request));
        return user(id);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UserPage users(UserFilter filter) {
        return users.findUsers(filter);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public User user(UUID id) {
        return users.findUser(id).orElseThrow(IdentityException::notFound);
    }

    @Override
    public User update(Actor actor, UUID id, Profile profile, RequestInfo request) {
        users.lockAdministration();
        requireAdministrator(actor, "USER_UPDATE");
        lockUser(id);
        users.updateProfile(id, normalized(profile), now());
        audit.record(USER_UPDATED, actor.userId(), "user", id, "Profile updated", request);
        return user(id);
    }

    @Override
    public User changeStatus(Actor actor, UUID id, UserStatus status, RequestInfo request) {
        users.lockAdministration();
        requireAdministrator(actor, "USER_STATUS_UPDATE");
        User user = lockUser(id);
        if (user.status() == status) {
            return user;
        }
        User.requireRoles(status, user.roles());
        if (status == UserStatus.INACTIVE) {
            protectAdministrator(user);
        }
        Instant now = now();
        users.updateStatus(id, status, now);
        if (status == UserStatus.INACTIVE) {
            lifecycle.revoke(id, null, actor.userId(), now, "User deactivated", request);
        }
        audit.record(status == UserStatus.ACTIVE ? USER_ACTIVATED : USER_DEACTIVATED,
                actor.userId(), "user", id, "User status changed", request);
        return user(id);
    }

    @Override
    public User changeRoles(Actor actor, UUID id, Set<String> roles, RequestInfo request) {
        users.lockAdministration();
        requireAdministrator(actor, "ROLE_ASSIGN");
        User user = lockUser(id);
        if (user.roles().equals(roles)) {
            return user;
        }
        if (actor.userId().equals(id) && !user.roles().containsAll(roles)) {
            throw IdentityException.forbidden();
        }
        requireKnownRoles(roles);
        User.requireRoles(user.status(), roles);
        if (!roles.contains(ADMIN)) {
            protectAdministrator(user);
        }
        Instant now = now();
        users.replaceRoles(id, roles, now);
        lifecycle.revoke(id, null, actor.userId(), now, "User roles changed", request);
        roles.stream().filter(role -> !user.roles().contains(role))
                .forEach(role -> audit.record(ROLE_ASSIGNED, actor.userId(), "user", id, role, request));
        user.roles().stream().filter(role -> !roles.contains(role))
                .forEach(role -> audit.record(ROLE_REMOVED, actor.userId(), "user", id, role, request));
        return user(id);
    }

    @Override
    @Transactional(noRollbackFor = IdentityException.class)
    public void changePassword(Actor actor, String current, String replacement, RequestInfo request) {
        User user = lockUser(actor.userId());
        lifecycle.requireLiveSession(actor, user, now());
        if (user.provider() != AuthProvider.LOCAL || !credentials.matches(user, current)) {
            rejections.record(Reason.PASSWORD_REJECTED, null, "user", user.id(), request);
            throw IdentityException.unauthenticated();
        }
        requireStrongPassword(replacement);
        String hash = credentials.encode(replacement);
        Instant now = now();
        users.updatePassword(user.id(), hash, now);
        lifecycle.revoke(user.id(), null, user.id(), now, "Password changed", request);
        audit.record(PASSWORD_CHANGED, user.id(), "user", user.id(), "Password changed", request);
    }

    private void requireAdministrator(Actor actor, String... permissions) {
        User user = users.lockUser(actor.userId()).orElseThrow(IdentityException::forbidden);
        lifecycle.requireLiveSession(actor, user, now());
        Set<String> required = Set.of(permissions);
        if (!user.roles().contains(ADMIN) || !actor.permissions().containsAll(required)
                || !authorization.permissionsFor(actor.userId()).containsAll(required)) {
            throw IdentityException.forbidden();
        }
    }

    private User lockUser(UUID id) {
        return users.lockUser(id).orElseThrow(IdentityException::notFound);
    }

    private void protectAdministrator(User user) {
        if (user.active() && user.roles().contains(ADMIN)) {
            if (users.countAdministrators() <= 1) {
                throw IdentityException.conflict("The last active administrator must be retained.");
            }
            if (user.provider() == AuthProvider.LOCAL && users.countLocalAdministrators() <= 1) {
                throw IdentityException.conflict("The last active local administrator must be retained.");
            }
        }
    }

    private void requireKnownRoles(Set<String> names) {
        if (!authorization.rolesExist(names)) {
            throw IdentityException.invalid("One or more roles do not exist.");
        }
    }

    private Profile normalized(Profile profile) {
        Objects.requireNonNull(profile);
        String email = User.normalize(profile.email());
        String username = User.normalize(profile.username());
        if (!username.matches("[a-z0-9][a-z0-9._-]{0,99}") || email.length() > 254
                || !email.matches("[^@\\s]+@[^@\\s]+")
                || profile.firstName().isBlank() || profile.lastName().isBlank()
                || profile.firstName().length() > 100 || profile.lastName().length() > 100) {
            throw IdentityException.invalid("Invalid user profile.");
        }
        return new Profile(profile.firstName().strip(), profile.lastName().strip(), email, username);
    }

    private void requireStrongPassword(String password) {
        if (password == null || password.isBlank() || password.length() < 15 || password.length() > 128) {
            throw IdentityException.invalid("Passwords must contain between 15 and 128 characters.");
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
