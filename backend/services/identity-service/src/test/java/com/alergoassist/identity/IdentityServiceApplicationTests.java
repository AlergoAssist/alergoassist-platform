
package com.alergoassist.identity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class IdentityServiceApplicationTests {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void contextLoads() {
    }

    @Test
    void databaseConnectionShouldBeAvailable() {
        Integer result = jdbcTemplate.queryForObject(
                "SELECT 1", Integer.class);

        assertThat(result).isEqualTo(1);
    }

    @Test
    void flywayMigrationsShouldBeSuccessful() {
        Integer migrations = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = true",
                Integer.class);

        assertThat(migrations).isEqualTo(4);
    }

    @Test
    void initialRolesShouldExist() {
        Integer roles = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM roles", Integer.class);

        assertThat(roles).isEqualTo(4);
    }

    @Test
    void initialPermissionsShouldExist() {
        Integer permissions = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM permissions", Integer.class);

        assertThat(permissions).isEqualTo(15);
    }

    @Test
    void rolePermissionAssignmentsShouldExist() {
        Integer assignments = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM role_permissions",
                Integer.class);

        assertThat(assignments).isEqualTo(23);
        assertThat(jdbcTemplate.queryForList("""
                SELECT r.name || ':' || p.code
                FROM role_permissions rp
                JOIN roles r ON r.id = rp.role_id
                JOIN permissions p ON p.id = rp.permission_id
                WHERE p.code IN ('PATIENT_APPOINTMENT_CONTEXT', 'APPOINTMENT_DOCTOR_VERIFY')
                """, String.class)).containsExactlyInAnyOrder(
                        "ADMIN:PATIENT_APPOINTMENT_CONTEXT", "ADMIN:APPOINTMENT_DOCTOR_VERIFY",
                        "ASSISTANT:PATIENT_APPOINTMENT_CONTEXT", "ASSISTANT:APPOINTMENT_DOCTOR_VERIFY",
                        "DOCTOR:PATIENT_APPOINTMENT_CONTEXT", "DOCTOR:APPOINTMENT_DOCTOR_VERIFY");
    }
}
