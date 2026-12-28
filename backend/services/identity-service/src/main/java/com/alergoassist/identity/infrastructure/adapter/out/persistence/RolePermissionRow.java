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
@Table(name = "role_permissions")
class RolePermissionRow {
    @EmbeddedId RolePermissionKey key;
    @Column(nullable = false) Instant assignedAt;

    protected RolePermissionRow() {}
}

@Embeddable
record RolePermissionKey(@Column(name = "role_id") UUID roleId,
                         @Column(name = "permission_id") UUID permissionId) implements Serializable {}
