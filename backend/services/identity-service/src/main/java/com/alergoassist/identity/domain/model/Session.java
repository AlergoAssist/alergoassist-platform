package com.alergoassist.identity.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record Session(UUID id, UUID userId, String refreshHash, Transport transport,
                      Instant createdAt, Instant expiresAt, Instant lastUsedAt, Instant revokedAt) {
    public static final Duration MAX_DURATION = Duration.ofHours(8);

    public enum Transport { WEB, NATIVE }

    public boolean activeAt(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    @Override
    public String toString() {
        return "Session[id=" + id + ", expiresAt=" + expiresAt + "]";
    }
}
