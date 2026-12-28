package com.alergoassist.identity.application.port.in;

import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface UserManagementUseCase {
    record Profile(String firstName, String lastName, String email, String username) {}
    record UserFilter(UserStatus status, String role, String search, int page, int size) {}
    record UserPage(List<User> content, int page, int size, long totalElements) {}

    User create(Actor actor, Profile profile, String password, Set<String> roles, RequestInfo request);
    User createDirectory(Actor actor, Profile profile, String directoryAccount, Set<String> roles, RequestInfo request);
    boolean bootstrap(Profile profile, String password, RequestInfo request);
    UserPage users(UserFilter filter);
    User user(UUID id);
    User update(Actor actor, UUID id, Profile profile, RequestInfo request);
    User changeStatus(Actor actor, UUID id, UserStatus status, RequestInfo request);
    User changeRoles(Actor actor, UUID id, Set<String> roles, RequestInfo request);
    void changePassword(Actor actor, String current, String replacement, RequestInfo request);
}
