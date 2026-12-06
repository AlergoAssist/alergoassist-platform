package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "permissions")
class PermissionRow {
    @Id UUID id;
    @Column(length = 100, nullable = false) String code;
    @Column(length = 255, nullable = false) String description;
    @Column(nullable = false) Instant createdAt;

    protected PermissionRow() {}
}
