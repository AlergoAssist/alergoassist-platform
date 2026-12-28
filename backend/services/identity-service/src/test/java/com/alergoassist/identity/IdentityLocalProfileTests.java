package com.alergoassist.identity;

import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(TestcontainersConfiguration.class)
@ActiveProfiles("local")
@SpringBootTest(properties = {
        "identity.security.allow-insecure-local-http=true",
        "identity.bootstrap.enabled=true",
        "identity.bootstrap.first-name=Initial",
        "identity.bootstrap.last-name=Administrator",
        "identity.bootstrap.username=bootstrap-test",
        "identity.bootstrap.email=bootstrap-test@example.test"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class IdentityLocalProfileTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void bootstrapPassword(DynamicPropertyRegistry properties) throws Exception {
        Path secret = Files.createTempFile("identity-bootstrap-test-", ".txt");
        secret.toFile().deleteOnExit();
        Files.writeString(secret, UUID.randomUUID() + System.lineSeparator());
        properties.add("identity.bootstrap.password-file", secret::toString);
    }

    @Test
    void supportsExplicitLocalHttpAndPublishesTheBearerApiSpecification() throws Exception {
        Cookie cookie = mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized())
                .andExpect(header().exists("X-CSRF-Token")).andReturn().getResponse().getCookie("identity-csrf");
        assertThat(cookie).isNotNull();
        assertThat(cookie.getSecure()).isFalse();
        assertThat(cookie.isHttpOnly()).isTrue();
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['401'].content['application/problem+json']")
                        .exists())
                .andExpect(jsonPath("$.paths['/internal/v1/users/{id}/verification'].get.security[0].bearerAuth").exists());
    }

    @Test
    void applicationRunnerBootstrapsAnAdministratorFromAnExternalFile() {
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN roles r ON r.id = ur.role_id
                WHERE u.username = 'bootstrap-test' AND u.status = 'ACTIVE'
                  AND u.password_hash LIKE '$argon2id$%' AND r.name = 'ADMIN'
                """, Long.class)).isEqualTo(1);
    }
}
