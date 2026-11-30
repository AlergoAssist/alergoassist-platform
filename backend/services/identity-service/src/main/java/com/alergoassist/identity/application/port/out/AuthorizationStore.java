package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface AuthorizationStore {
    Set<String> permissionsFor(UUID userId);
    boolean rolesExist(Set<String> names);
    List<Role> roles();
    Optional<Role> role(UUID id);
    List<Permission> permissions();
}
