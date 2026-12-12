package com.alergoassist.identity.application.port.in;

import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import java.util.List;
import java.util.UUID;

public interface AuthorizationQueryUseCase {
    List<Role> roles();
    Role role(UUID id);
    List<Permission> permissions();
}
