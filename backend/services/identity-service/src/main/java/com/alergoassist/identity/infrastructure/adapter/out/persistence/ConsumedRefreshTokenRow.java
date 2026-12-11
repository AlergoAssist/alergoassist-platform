package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "consumed_refresh_tokens")
class ConsumedRefreshTokenRow {
    @Id @Column(length = 255) String tokenHash;
    @Column(nullable = false) UUID sessionId;

    protected ConsumedRefreshTokenRow() {}
}
