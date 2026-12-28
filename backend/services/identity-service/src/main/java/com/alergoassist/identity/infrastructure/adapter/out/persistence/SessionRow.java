package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "sessions")
class SessionRow {
    @Id UUID id;
    @Column(nullable = false) UUID userId;
    @Column(length = 255, nullable = false) String refreshTokenHash;
    @Column(length = 10, nullable = false) String transport;
    @Column(nullable = false) Instant createdAt;
    @Column(nullable = false) Instant expiresAt;
    @Column(nullable = false) Instant lastUsedAt;
    Instant revokedAt;

    protected SessionRow() {}
}
