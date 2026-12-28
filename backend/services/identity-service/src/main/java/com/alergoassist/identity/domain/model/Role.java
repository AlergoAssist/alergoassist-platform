package com.alergoassist.identity.domain.model;

import java.util.Set;
import java.util.UUID;

public record Role(UUID id, String name, String description, Set<String> permissions) {
    public Role {
        permissions = Set.copyOf(permissions);
    }
}
