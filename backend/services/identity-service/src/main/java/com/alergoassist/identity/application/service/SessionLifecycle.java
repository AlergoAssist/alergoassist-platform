package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.Actor;
import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.out.SessionStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuditEventType;
import com.alergoassist.identity.domain.model.User;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class SessionLifecycle {
    private final SessionStore sessions;
    private final IdentityAudit audit;

    SessionLifecycle(SessionStore sessions, IdentityAudit audit) {
        this.sessions = sessions;
        this.audit = audit;
    }

    void requireLiveSession(Actor actor, User user, Instant now) {
        if (!user.active() || sessions.findSession(actor.sessionId())
                .filter(session -> session.userId().equals(user.id()) && session.activeAt(now)).isEmpty()) {
            throw IdentityException.unauthenticated();
        }
    }

    void revoke(UUID userId, UUID sessionId, UUID actorId, Instant now, String reason, RequestInfo request) {
        sessions.revokeSessions(userId, sessionId, now)
                .forEach(id -> audit.record(AuditEventType.SESSION_REVOKED, actorId, "session", id, reason, request));
    }
}
