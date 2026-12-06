package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.port.in.AuthorizationQueryUseCase;
import com.alergoassist.identity.infrastructure.adapter.in.rest.IdentityDtos.PermissionResponse;
import com.alergoassist.identity.infrastructure.adapter.in.rest.IdentityDtos.RoleResponse;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthorizationController {
    private final AuthorizationQueryUseCase identity;

    public AuthorizationController(AuthorizationQueryUseCase identity) {
        this.identity = identity;
    }

    @GetMapping("/api/v1/roles")
    @Operation(summary = "List the role catalog")
    List<RoleResponse> roles() {
        return identity.roles().stream().map(RoleResponse::from).toList();
    }

    @GetMapping("/api/v1/roles/{id}")
    @Operation(summary = "Retrieve a role and its permissions")
    RoleResponse role(@PathVariable UUID id) {
        return RoleResponse.from(identity.role(id));
    }

    @GetMapping("/api/v1/permissions")
    @Operation(summary = "List the permission catalog")
    List<PermissionResponse> permissions() {
        return identity.permissions().stream().map(PermissionResponse::from).toList();
    }
}
