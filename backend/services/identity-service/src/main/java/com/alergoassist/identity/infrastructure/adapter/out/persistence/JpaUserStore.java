package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserFilter;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserPage;
import com.alergoassist.identity.application.port.out.UserStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JpaUserStore implements UserStore {
    private final UserRepository users;
    private final EntityManager entities;
    private final JdbcClient jdbc;

    JpaUserStore(UserRepository users, EntityManager entities, JdbcClient jdbc) {
        this.users = users;
        this.entities = entities;
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UUID> findLogin(String identifier) {
        return users.findIdByUsername(identifier);
    }

    @Override
    public Optional<User> findUser(UUID id) {
        return users.findById(id).map(row -> IdentityMapper.user(row, roleNames(List.of(id)).getOrDefault(id, Set.of())));
    }

    @Override
    public Optional<User> lockUser(UUID id) {
        // Load the user and assignments in separate statements after the lock has been acquired.
        return jdbc.sql("SELECT id FROM users WHERE id = :id FOR UPDATE")
                .param("id", id).query(UUID.class).optional().flatMap(this::findUser);
    }

    @Override
    public void lockAdministration() {
        jdbc.sql("SELECT id FROM roles WHERE name = 'ADMIN' FOR UPDATE").query(UUID.class).single();
    }

    @Override
    public long countAdministrators() {
        return users.countActiveAdministrators("");
    }

    @Override
    public long countLocalAdministrators() {
        return users.countActiveAdministrators(AuthProvider.LOCAL.name());
    }

    @Override
    public boolean hasUsers() {
        return users.existsBy();
    }

    @Override
    public void insertUser(UUID id, Profile profile, String passwordHash, Instant now) {
        persist(IdentityMapper.newUser(id, profile, AuthProvider.LOCAL, passwordHash, null, now));
    }

    @Override
    public void insertDirectoryUser(UUID id, Profile profile, UUID objectGuid, Instant now) {
        persist(IdentityMapper.newUser(id, profile, AuthProvider.ACTIVE_DIRECTORY, null, objectGuid.toString(), now));
    }

    private void persist(UserRow row) {
        entities.persist(row);
        flushProfile();
    }

    @Override
    public UserPage findUsers(UserFilter filter) {
        var pagination = PageRequest.of(filter.page(), filter.size(), Sort.by("lastName", "firstName", "id"));
        String status = filter.status() == null ? "" : filter.status().name();
        String role = filter.role() == null ? "" : filter.role();
        String search = filter.search() == null || filter.search().isBlank() ? "" : User.normalize(filter.search());
        var result = users.findPage(status, role, search, pagination);
        var names = roleNames(result.getContent().stream().map(row -> row.id).toList());
        List<User> content = result.stream()
                .map(row -> IdentityMapper.user(row, names.getOrDefault(row.id, Set.of()))).toList();
        return new UserPage(content, filter.page(), filter.size(), result.getTotalElements());
    }

    @Override
    public void updateProfile(UUID id, Profile profile, Instant now) {
        IdentityMapper.updateProfile(users.findById(id).orElseThrow(), profile, now);
        flushProfile();
    }

    private void flushProfile() {
        try {
            entities.flush();
        } catch (ConstraintViolationException exception) {
            String constraint = exception.getConstraintName();
            if ("23505".equals(exception.getSQLState())
                    && ("users_email_key".equals(constraint) || "users_username_key".equals(constraint))) {
                throw IdentityException.conflict("Email or username already exists.");
            }
            if ("23505".equals(exception.getSQLState()) && "users_external_id_key".equals(constraint)) {
                throw IdentityException.conflict("Directory account is already linked.");
            }
            throw exception;
        }
    }

    @Override
    public void updateStatus(UUID id, UserStatus status, Instant now) {
        UserRow row = users.findById(id).orElseThrow();
        row.status = status.name();
        row.updatedAt = now;
    }

    @Override
    public void updatePassword(UUID id, String passwordHash, Instant now) {
        UserRow row = users.findById(id).orElseThrow();
        row.passwordHash = passwordHash;
        row.updatedAt = now;
    }

    @Override
    public void updateLastLogin(UUID id, Instant now) {
        users.findById(id).orElseThrow().lastLoginAt = now;
    }

    @Override
    public void replaceRoles(UUID id, Set<String> roles, Instant now) {
        if (roles.isEmpty()) {
            jdbc.sql("DELETE FROM user_roles WHERE user_id = :id").param("id", id).update();
        } else {
            jdbc.sql("""
                    DELETE FROM user_roles WHERE user_id = :id
                    AND role_id NOT IN (SELECT id FROM roles WHERE name IN (:roles))
                    """).param("id", id).param("roles", roles).update();
            jdbc.sql("""
                    INSERT INTO user_roles (user_id, role_id, assigned_at)
                    SELECT :id, id, :now FROM roles WHERE name IN (:roles) ON CONFLICT DO NOTHING
                    """).param("id", id).param("roles", roles).param("now", Timestamp.from(now)).update();
        }
        users.findById(id).orElseThrow().updatedAt = now;
    }

    private Map<UUID, Set<String>> roleNames(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return users.memberships(ids).stream().collect(Collectors.groupingBy(UserRepository.Membership::getUserId,
                Collectors.mapping(UserRepository.Membership::getRoleName, Collectors.toSet())));
    }
}
