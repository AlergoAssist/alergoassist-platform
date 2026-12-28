package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.domain.model.Session;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SessionStore {
    record RefreshMatch(UUID id, UUID userId) {}

    void insertSession(Session session);
    Optional<RefreshMatch> findSessionByRefreshHash(String hash);
    Optional<Session> findSession(UUID id);
    void rotateSession(Session session, String nextHash, Instant now);
    List<UUID> revokeSessions(UUID userId, UUID sessionId, Instant now);
}
