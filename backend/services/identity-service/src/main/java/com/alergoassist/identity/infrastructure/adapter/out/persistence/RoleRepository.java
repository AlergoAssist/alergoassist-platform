package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface RoleRepository extends JpaRepository<RoleRow, UUID> {
    @Query("select r from RoleRow r left join fetch r.permissions order by r.name")
    List<RoleRow> findCatalog();

    @Query("select r from RoleRow r left join fetch r.permissions where r.id = :id")
    Optional<RoleRow> findWithPermissions(UUID id);

    long countByNameIn(Collection<String> names);

    @Query("""
            select distinct p.code from UserRoleRow m join RoleRow r on m.key.roleId = r.id
            join r.permissions p where m.key.userId = :userId
            """)
    Set<String> findPermissionCodes(UUID userId);
}
