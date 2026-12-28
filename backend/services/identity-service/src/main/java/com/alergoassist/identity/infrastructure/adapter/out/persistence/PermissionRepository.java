package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface PermissionRepository extends JpaRepository<PermissionRow, UUID> {
    List<PermissionRow> findAllByOrderByCode();
}
