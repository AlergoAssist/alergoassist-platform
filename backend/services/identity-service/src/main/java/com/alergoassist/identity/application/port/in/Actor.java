package com.alergoassist.identity.application.port.in;

import java.util.Set;
import java.util.UUID;

public record Actor(UUID userId, UUID sessionId, Set<String> permissions) {
    public Actor {
        permissions = Set.copyOf(permissions);
    }
}
