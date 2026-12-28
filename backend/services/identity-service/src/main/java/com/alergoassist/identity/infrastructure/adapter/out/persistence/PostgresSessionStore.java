package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.application.port.out.SessionStore;
import com.alergoassist.identity.domain.model.Session;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PostgresSessionStore implements SessionStore {
    private final SessionRepository sessions;
    private final EntityManager entities;
    private final JdbcClient jdbc;

    PostgresSessionStore(SessionRepository sessions, EntityManager entities, JdbcClient jdbc) {
        this.sessions = sessions;
        this.entities = entities;
        this.jdbc = jdbc;
    }

    @Override
    public void insertSession(Session session) {
        entities.persist(IdentityMapper.sessionRow(session));
    }

    @Override
    public Optional<RefreshMatch> findSessionByRefreshHash(String hash) {
        // This lookup runs before taking the user lock. It must not cache a SessionRow in JPA.
        return jdbc.sql("""
                SELECT id, user_id FROM sessions WHERE refresh_token_hash = :hash
                UNION ALL
                SELECT s.id, s.user_id FROM consumed_refresh_tokens t JOIN sessions s ON s.id = t.session_id
                WHERE t.token_hash = :hash
                """).param("hash", hash).query((row, index) ->
                    new RefreshMatch(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class))).optional();
    }

    @Override
    public Optional<Session> findSession(UUID id) {
        return sessions.findById(id).map(IdentityMapper::session);
    }

    @Override
    public void rotateSession(Session session, String nextHash, Instant now) {
        jdbc.sql("INSERT INTO consumed_refresh_tokens (token_hash, session_id) VALUES (:hash, :id)")
                .param("id", session.id()).param("hash", session.refreshHash()).update();
        jdbc.sql("UPDATE sessions SET refresh_token_hash = :hash, last_used_at = GREATEST(:now, last_used_at) WHERE id = :id")
                .param("id", session.id()).param("hash", nextHash).param("now", Timestamp.from(now)).update();
    }

    @Override
    public List<UUID> revokeSessions(UUID userId, UUID sessionId, Instant now) {
        String sql = """
                UPDATE sessions SET revoked_at = GREATEST(:now, created_at)
                WHERE user_id = :userId AND revoked_at IS NULL AND expires_at > :now
                """;
        JdbcClient.StatementSpec statement = sessionId == null
                ? jdbc.sql(sql + " RETURNING id")
                : jdbc.sql(sql + " AND id = :id RETURNING id").param("id", sessionId);
        return statement.param("userId", userId).param("now", Timestamp.from(now)).query(UUID.class).list();
    }
}
