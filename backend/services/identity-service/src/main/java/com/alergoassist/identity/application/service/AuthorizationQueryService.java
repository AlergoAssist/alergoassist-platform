package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.AuthorizationQueryUseCase;
import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AuthorizationQueryService implements AuthorizationQueryUseCase {
    private final AuthorizationStore authorization;

    public AuthorizationQueryService(AuthorizationStore authorization) {
        this.authorization = authorization;
    }

    @Override
    public List<Role> roles() {
        return authorization.roles();
    }

    @Override
    public Role role(UUID id) {
        return authorization.role(id).orElseThrow(IdentityException::notFound);
    }

    @Override
    public List<Permission> permissions() {
        return authorization.permissions();
    }
}
