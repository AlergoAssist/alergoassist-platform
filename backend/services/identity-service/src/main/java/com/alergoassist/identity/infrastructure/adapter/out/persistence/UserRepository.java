package com.alergoassist.identity.infrastructure.adapter.out.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface UserRepository extends JpaRepository<UserRow, UUID> {
    interface Membership {
        UUID getUserId();
        String getRoleName();
    }

    @Query("select u.id from UserRow u where u.username = :username")
    Optional<UUID> findIdByUsername(String username);

    boolean existsBy();

    @Query("""
            select u from UserRow u
            where (:status = '' or u.status = :status)
              and (:role = '' or exists (
                  select 1 from UserRoleRow membership join RoleRow r on r.id = membership.key.roleId
                  where membership.key.userId = u.id and r.name = :role))
              and (:search = '' or locate(:search, u.username) > 0 or locate(:search, u.email) > 0
                  or locate(:search, lower(concat(u.firstName, ' ', u.lastName))) > 0)
            """)
    Page<UserRow> findPage(String status, String role, String search, Pageable page);

    @Query("""
            select m.key.userId as userId, r.name as roleName
            from UserRoleRow m join RoleRow r on r.id = m.key.roleId where m.key.userId in :ids
            """)
    List<Membership> memberships(Collection<UUID> ids);

    @Query("""
            select count(u) from UserRow u join UserRoleRow m on m.key.userId = u.id
            join RoleRow r on r.id = m.key.roleId where r.name = 'ADMIN' and u.status = 'ACTIVE'
            and (:provider = '' or u.authProvider = :provider)
            """)
    long countActiveAdministrators(String provider);
}
