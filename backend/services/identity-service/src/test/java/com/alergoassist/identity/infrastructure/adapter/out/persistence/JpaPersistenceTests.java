package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.TestcontainersConfiguration;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserFilter;
import com.alergoassist.identity.application.port.out.AuditStore;
import com.alergoassist.identity.application.port.out.SessionStore;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.domain.model.AuditEvent;
import com.alergoassist.identity.domain.model.AuditEventType;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JpaPersistenceTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired UserStore users;
    @Autowired SessionStore sessions;
    @Autowired AuditStore audit;
    @Autowired EntityManager entities;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;

    @Test
    @Transactional
    void loadsPagedMembershipsInOneQueryAndPreservesLiteralSearch() {
        create("jpa-first", "Page%First", Set.of("DOCTOR", "NURSE"));
        create("jpa-second", "Page%Second", Set.of("DOCTOR"));
        create("jpa-third", "Page%Third", Set.of("DOCTOR"));
        create("jpa-nurse", "Page%Excluded", Set.of("NURSE"));
        create("jpa-literal", "PageLiteral", Set.of("DOCTOR"));
        entities.flush();
        entities.clear();

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        long initialQueries = statistics.getQueryExecutionCount();
        try {
            var page = users.findUsers(new UserFilter(UserStatus.ACTIVE, "DOCTOR", "page%", 0, 2));
            assertThat(page.totalElements()).isEqualTo(3);
            assertThat(page.content()).extracting(User::username).containsExactly("jpa-first", "jpa-second");
            assertThat(page.content().getFirst().roles()).containsExactlyInAnyOrder("DOCTOR", "NURSE");
            assertThat(statistics.getQueryExecutionCount() - initialQueries).isEqualTo(3);
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
    }

    @Test
    @Transactional
    void queriesCatalogAndKeepsTheAssignmentTimestampForRetainedRoles() {
        UUID id = create("jpa-membership", "Membership", Set.of("ADMIN", "DOCTOR"));
        users.replaceRoles(id, Set.of("DOCTOR", "ASSISTANT"), NOW.plusSeconds(5));
        entities.flush();
        entities.clear();

        assertThat(userRepository.findIdByUsername("jpa-membership")).contains(id);
        assertThat(roleRepository.findPermissionCodes(id)).contains("DOCTOR_VERIFY", "PATIENT_ASSIGN")
                .doesNotContain("USER_CREATE");
        var admin = roleRepository.findCatalog().stream().filter(role -> "ADMIN".equals(role.name)).findFirst().orElseThrow();
        assertThat(IdentityMapper.role(admin).permissions()).contains("USER_CREATE")
                .doesNotContain("PATIENT_CREATE", "PATIENT_READ", "PATIENT_UPDATE", "PATIENT_ASSIGN");
        Timestamp assignedAt = jdbc.queryForObject("""
                SELECT ur.assigned_at FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                WHERE ur.user_id = ? AND r.name = 'DOCTOR'
                """, Timestamp.class, id);
        assertThat(assignedAt.toInstant()).isEqualTo(NOW);
    }

    @Test
    void rollsBackJpaChangesAndJdbcRotationAndAuditTogether() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        String originalHash = UUID.randomUUID().toString();
        String newHash = UUID.randomUUID().toString();
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            users.insertUser(userId, profile("jpa-rollback", "Rollback"), "test-hash", NOW);
            users.replaceRoles(userId, Set.of("DOCTOR"), NOW);
            Session session = new Session(sessionId, userId, originalHash, Session.Transport.NATIVE,
                    NOW, NOW.plusSeconds(3600), NOW, null);
            sessions.insertSession(session);
            entities.flush();
            sessions.rotateSession(sessions.findSession(sessionId).orElseThrow(), newHash, NOW.plusSeconds(1));
            assertThat(sessions.findSessionByRefreshHash(originalHash))
                    .contains(new SessionStore.RefreshMatch(sessionId, userId));
            assertThat(sessions.findSessionByRefreshHash(newHash))
                    .contains(new SessionStore.RefreshMatch(sessionId, userId));
            audit.writeAudit(new AuditEvent(userId, AuditEventType.TOKEN_REFRESHED, "session", sessionId,
                    "Test rotation", null, correlation, NOW.plusSeconds(1)));
            transaction.setRollbackOnly();
        });
        assertThat(userRepository.findById(userId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE id = ?", Long.class, sessionId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumed_refresh_tokens WHERE session_id = ?",
                Long.class, sessionId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE correlation_id = ?",
                Long.class, correlation)).isZero();
    }

    private UUID create(String username, String firstName, Set<String> roles) {
        UUID id = UUID.randomUUID();
        users.insertUser(id, profile(username, firstName), "test-hash", NOW);
        users.replaceRoles(id, roles, NOW);
        return id;
    }

    private Profile profile(String username, String firstName) {
        return new Profile(firstName, "Account", username + "@example.test", username);
    }
}
