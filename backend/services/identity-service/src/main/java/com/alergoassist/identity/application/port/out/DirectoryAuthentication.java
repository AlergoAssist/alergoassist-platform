package com.alergoassist.identity.application.port.out;

import java.util.Optional;
import java.util.UUID;

public interface DirectoryAuthentication {
    boolean authenticate(String externalId, String password);

    Optional<UUID> findActiveIdentity(String accountName);

    boolean isActive(String externalId);

    final class Unavailable extends RuntimeException {
        public Unavailable() {
            super("Directory service is unavailable.");
        }
    }
}
