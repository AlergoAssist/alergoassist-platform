package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserFilter;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserPage;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface UserStore {
    Optional<UUID> findLogin(String identifier);
    Optional<User> findUser(UUID id);
    Optional<User> lockUser(UUID id);
    void lockAdministration();
    long countAdministrators();
    long countLocalAdministrators();
    boolean hasUsers();
    void insertUser(UUID id, Profile profile, String passwordHash, Instant now);
    void insertDirectoryUser(UUID id, Profile profile, UUID objectGuid, Instant now);
    UserPage findUsers(UserFilter filter);
    void updateProfile(UUID id, Profile profile, Instant now);
    void updateStatus(UUID id, UserStatus status, Instant now);
    void updatePassword(UUID id, String passwordHash, Instant now);
    void updateLastLogin(UUID id, Instant now);
    void replaceRoles(UUID id, Set<String> roles, Instant now);
}
