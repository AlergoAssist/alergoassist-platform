package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.Actor;
import com.alergoassist.identity.application.port.in.AuthenticationUseCase;
import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.application.port.out.Credentials;
import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.alergoassist.identity.application.port.out.SessionStore;
import com.alergoassist.identity.application.port.out.TokenIssuer;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.Session.Transport;
import com.alergoassist.identity.domain.model.User;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.alergoassist.identity.domain.model.AuditEventType.*;

@Service
@Transactional
public class AuthenticationService implements AuthenticationUseCase {
    private final UserStore users;
    private final SessionStore sessions;
    private final AuthorizationStore authorization;
    private final Credentials credentials;
    private final Optional<DirectoryAuthentication> directory;
    private final TokenIssuer tokens;
    private final IdentityAudit audit;
    private final SecurityRejectionAudit rejections;
    private final SessionLifecycle lifecycle;
    private final Clock clock;

    public AuthenticationService(UserStore users, SessionStore sessions, AuthorizationStore authorization,
                                 Credentials credentials, TokenIssuer tokens, IdentityAudit audit,
                                 SecurityRejectionAudit rejections, SessionLifecycle lifecycle, Clock clock,
                                 Optional<DirectoryAuthentication> directory) {
        this.users = users;
        this.sessions = sessions;
        this.authorization = authorization;
        this.credentials = credentials;
        this.directory = directory;
        this.tokens = tokens;
        this.audit = audit;
        this.rejections = rejections;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    @Override
    @Transactional(noRollbackFor = IdentityException.class)
    public Tokens login(String username, String password, Transport transport, RequestInfo request) {
        String normalized = User.normalize(username);
        User user = users.findLogin(normalized).flatMap(users::lockUser).orElse(null);
        boolean eligible = user != null && user.active() && user.username().equals(normalized);
        if (!validCredentials(eligible ? user : null, password) || !eligible) {
            rejections.record(Reason.INVALID_LOGIN, null, "authentication", null, request);
            throw IdentityException.unauthenticated();
        }

        Instant now = now();
        String refresh = tokens.newRefreshToken();
        Session session = new Session(UUID.randomUUID(), user.id(), tokens.hashRefreshToken(refresh),
                transport, now, now.plus(Session.MAX_DURATION), now, null);
        sessions.insertSession(session);
        users.updateLastLogin(user.id(), now);
        audit.record(LOGIN_SUCCESS, user.id(), "session", session.id(), "Login succeeded", request);
        return issue(user, session, refresh, now);
    }

    private boolean validCredentials(User user, String password) {
        if (user == null || user.provider() == AuthProvider.LOCAL) {
            return credentials.matches(user, password);
        }
        try {
            return directory.map(adapter -> adapter.authenticate(user.externalId(), password)).orElse(false);
        } catch (DirectoryAuthentication.Unavailable exception) {
            return false;
        }
    }

    @Override
    @Transactional(noRollbackFor = IdentityException.class)
    public Tokens refresh(String token, Transport transport, RequestInfo request) {
        String hash = tokens.hashRefreshToken(token);
        SessionStore.RefreshMatch candidate = sessions.findSessionByRefreshHash(hash)
                .orElseThrow(() -> failedRefresh(request));
        User user = users.lockUser(candidate.userId()).orElseThrow(() -> failedRefresh(request));
        Session session = sessions.findSession(candidate.id()).orElseThrow(() -> failedRefresh(request));
        Instant now = now();
        Instant expiry = session.expiresAt().truncatedTo(ChronoUnit.SECONDS);
        if (!user.active() || session.transport() != transport || !session.activeAt(now)
                || !now.isBefore(expiry)) {
            throw failedRefresh(request);
        }
        if (!session.refreshHash().equals(hash)) {
            lifecycle.revoke(user.id(), session.id(), user.id(), now, "Refresh token reuse", request);
            audit.record(ACCESS_DENIED, user.id(), "session", session.id(), "Refresh token reuse", request);
            throw IdentityException.unauthenticated();
        }
        if (user.provider() == AuthProvider.ACTIVE_DIRECTORY) {
            requireActiveDirectoryAccount(user, session, request);
            now = now();
            if (!now.isBefore(expiry)) {
                throw failedRefresh(request);
            }
        }

        String replacement = tokens.newRefreshToken();
        sessions.rotateSession(session, tokens.hashRefreshToken(replacement), now);
        audit.record(TOKEN_REFRESHED, user.id(), "session", session.id(), "Refresh token rotated", request);
        return issue(user, session, replacement, now);
    }

    private void requireActiveDirectoryAccount(User user, Session session, RequestInfo request) {
        DirectoryAuthentication adapter = directory.orElseThrow(() -> failedRefresh(request));
        boolean active;
        try {
            active = adapter.isActive(user.externalId());
        } catch (DirectoryAuthentication.Unavailable exception) {
            throw IdentityException.directoryUnavailable();
        }
        if (!active) {
            lifecycle.revoke(user.id(), session.id(), user.id(), now(), "Directory account inactive or missing", request);
            throw failedRefresh(request);
        }
    }

    private IdentityException failedRefresh(RequestInfo request) {
        rejections.record(Reason.INVALID_REFRESH, null, "authentication", null, request);
        return IdentityException.unauthenticated();
    }

    private Tokens issue(User user, Session session, String refresh, Instant now) {
        TokenIssuer.AccessToken access = tokens.issue(user, session, authorization.permissionsFor(user.id()), now);
        return new Tokens(access.value(), refresh, access.expiresAt(), session.expiresAt());
    }

    @Override
    public void logout(Actor actor, boolean all, RequestInfo request) {
        User user = lockUser(actor.userId());
        Instant now = now();
        if (all) {
            lifecycle.requireLiveSession(actor, user, now);
        }
        UUID target = all ? null : actor.sessionId();
        lifecycle.revoke(user.id(), target, user.id(), now, "Logout", request);
        audit.record(all ? LOGOUT_ALL : LOGOUT, user.id(), "session", target, "Logout", request);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public User me(Actor actor) {
        return users.findUser(actor.userId()).filter(User::active).orElseThrow(IdentityException::unauthenticated);
    }

    private User lockUser(UUID id) {
        return users.lockUser(id).orElseThrow(IdentityException::notFound);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
