package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class JpaAuthorizationStore implements AuthorizationStore {
    private final RoleRepository roles;
    private final PermissionRepository permissions;

    JpaAuthorizationStore(RoleRepository roles, PermissionRepository permissions) {
        this.roles = roles;
        this.permissions = permissions;
    }

    @Override
    public Set<String> permissionsFor(UUID userId) {
        return roles.findPermissionCodes(userId);
    }

    @Override
    public boolean rolesExist(Set<String> names) {
        return names.isEmpty() || roles.countByNameIn(names) == names.size();
    }

    @Override
    public List<Role> roles() {
        return roles.findCatalog().stream().map(IdentityMapper::role).toList();
    }

    @Override
    public Optional<Role> role(UUID id) {
        return roles.findWithPermissions(id).map(IdentityMapper::role);
    }

    @Override
    public List<Permission> permissions() {
        return permissions.findAllByOrderByCode().stream().map(IdentityMapper::permission).toList();
    }
}
