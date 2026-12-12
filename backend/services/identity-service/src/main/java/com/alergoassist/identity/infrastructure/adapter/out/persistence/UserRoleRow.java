package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_roles")
class UserRoleRow {
    @EmbeddedId UserRoleKey key;
    @Column(nullable = false) Instant assignedAt;

    protected UserRoleRow() {}
}

@Embeddable
record UserRoleKey(UUID userId, UUID roleId) implements Serializable {}
