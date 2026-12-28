package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
class UserRow {
    @Id UUID id;
    @Column(length = 100, nullable = false) String firstName;
    @Column(length = 100, nullable = false) String lastName;
    @Column(length = 254, nullable = false) String email;
    @Column(length = 100, nullable = false) String username;
    @Column(length = 255) String passwordHash;
    @Column(length = 30, nullable = false) String authProvider;
    @Column(length = 255) String externalId;
    @Column(length = 20, nullable = false) String status;
    Instant lastLoginAt;
    @Column(nullable = false) Instant createdAt;
    @Column(nullable = false) Instant updatedAt;

    protected UserRow() {}
}
