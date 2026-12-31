package com.alergoassist.identity;

import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.in.UserManagementUseCase;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.alergoassist.identity.infrastructure.config.IdentitySettings;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "identity.security.allowed-origins=https://ui.example.test",
        "identity.security.rate-limit-requests=20",
        "identity.security.allow-insecure-local-http=true"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IdentityApiTests {
    private static final String AUTH = "/api/v1/auth";
    private static final String USERS = "/api/v1/users";
    private static final String NATIVE_HEADER = "X-Identity-Client";
    private static final String CSRF = "X-CSRF-Token";
    private static final String ORIGIN = "https://ui.example.test";
    private static final String ADMIN = "initial-admin";
    private static final String PASSWORD = UUID.randomUUID().toString();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserManagementUseCase identity;
    @Autowired IdentitySettings settings;
    @Autowired MeterRegistry metrics;
    @Autowired JwtEncoder encoder;
    @Autowired @Qualifier("identityJwtDecoder") JwtDecoder decoder;
    @MockitoBean DirectoryAuthentication directory;

    private final AtomicInteger client = new AtomicInteger();
    private String address;

    @BeforeAll
    void createInitialAdministrator() {
        var profile = new Profile("Initial", "Administrator", "admin@example.test", ADMIN);
        var request = new RequestInfo(UUID.randomUUID(), null);
        assertThat(identity.bootstrap(profile, PASSWORD, request)).isTrue();
        assertThat(identity.bootstrap(profile, UUID.randomUUID().toString(), request)).isFalse();
    }

    @BeforeEach
    void useIsolatedRateLimitBucket() {
        address = "192.0.2." + client.incrementAndGet();
    }

    @Test
    void loginNormalizesUsernameAndPersistsFailureAuditAcrossRejectedAttempts() throws Exception {
        JsonNode admin = login(" INITIAL-ADMIN ", PASSWORD);
        Jwt claims = decoder.decode(admin.get("accessToken").asText());
        assertThat(claims.getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat(claims.getClaimAsStringList("permissions")).contains("USER_CREATE")
                .doesNotContain("PATIENT_READ", "PATIENT_ASSIGN");
        assertThat(jdbc.queryForObject("SELECT refresh_token_hash FROM sessions WHERE id = ?", String.class,
                UUID.fromString(claims.getClaimAsString("sid")))).matches("[0-9a-f]{64}")
                .isNotEqualTo(admin.get("refreshToken").asText());

        UUID correlation = UUID.randomUUID();
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody(ADMIN, "incorrect"))
                        .header("X-Correlation-ID", correlation))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Authentication failed."))
                .andExpect(jsonPath("$.correlationId").value(correlation.toString()));
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("missing-user", "incorrect")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Authentication failed."));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE event_type = 'LOGIN_FAILED' AND correlation_id = ?
                """, Long.class, correlation)).isEqualTo(1);
    }

    @Test
    void managesUsersAndEnforcesPermissionsOnCatalogAndVerification() throws Exception {
        String admin = login(ADMIN, PASSWORD).get("accessToken").asText();
        JsonNode doctor = create(admin, "doctor-one", "DOCTOR", "NURSE");
        JsonNode assistant = create(admin, "assistant-one", "ASSISTANT");
        String doctorId = doctor.get("id").asText();
        String assistantToken = login("assistant-one", PASSWORD).get("accessToken").asText();
        String doctorToken = login("doctor-one", PASSWORD).get("accessToken").asText();

        mvc.perform(authorized(get(USERS + "/" + doctorId), admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roles.length()").value(2))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        mvc.perform(authorized(get(USERS + "/invalid-id"), admin)).andExpect(status().isBadRequest());
        mvc.perform(authorized(get(USERS).param("role", "DOCTOR").param("search", "doctor-one"), admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(authorized(get(USERS).param("size", "101"), admin)).andExpect(status().isBadRequest());
        mvc.perform(authorized(get(USERS), assistantToken)).andExpect(status().isForbidden());
        mvc.perform(authorized(get("/actuator/prometheus"), assistantToken)).andExpect(status().isForbidden());
        mvc.perform(authorized(get(USERS + "/doctors"), assistantToken)).andExpect(status().isOk());
        mvc.perform(authorized(get(USERS + "/doctors"), doctorToken)).andExpect(status().isForbidden());

        String verification = "/internal/v1/users/" + doctorId + "/verification";
        mvc.perform(authorized(get(verification), assistantToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(doctorId)).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.roles[0]").value("DOCTOR")).andExpect(jsonPath("$.email").doesNotExist());
        mvc.perform(authorized(get(verification), admin)).andExpect(status().isForbidden());
        mvc.perform(get(verification).secure(true).with(jwt().jwt(token -> token.subject(doctorId))
                .authorities(() -> "DOCTOR_VERIFY"))).andExpect(status().isForbidden());
        mvc.perform(get(verification).secure(true).with(jwt().jwt(token -> token.subject(doctorId))
                .authorities(() -> "PATIENT_ASSIGN"))).andExpect(status().isForbidden());
        mvc.perform(get(verification).secure(true)).andExpect(status().isUnauthorized());

        mvc.perform(authorized(post(USERS).contentType(MediaType.APPLICATION_JSON)
                .content(userBody(" DOCTOR-ONE ", List.of("DOCTOR"))), admin)).andExpect(status().isConflict());
        mvc.perform(authorized(put(USERS + "/" + doctorId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("firstName", "Updated", "lastName", "Account",
                        "email", " UPDATED@EXAMPLE.TEST ", "username", " DOCTOR-ONE "))), admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value("updated@example.test"));

        String roles = "/api/v1/roles";
        JsonNode catalog = read(mvc.perform(authorized(get(roles), admin)).andExpect(status().isOk()).andReturn());
        mvc.perform(authorized(get(roles + "/" + catalog.get(0).get("id").asText()), admin)).andExpect(status().isOk());
        mvc.perform(authorized(get("/api/v1/permissions"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(15));

        JsonNode session = login("doctor-one", PASSWORD);
        mvc.perform(authorized(put(USERS + "/" + doctorId + "/roles").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roles\":[\"DOCTOR\"]}"), admin)).andExpect(status().isOk());
        refresh(session.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        JsonNode beforeDeactivation = login("doctor-one", PASSWORD);
        mvc.perform(authorized(patch(USERS + "/" + doctorId + "/status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"INACTIVE\"}"), admin)).andExpect(status().isOk());
        refresh(beforeDeactivation.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("doctor-one", PASSWORD)))
                .andExpect(status().isUnauthorized());
        mvc.perform(authorized(get(verification), assistantToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"));
        mvc.perform(authorized(get("/internal/v1/users/" + assistant.get("id").asText() + "/verification"),
                assistantToken)).andExpect(status().isOk()).andExpect(jsonPath("$.roles").isEmpty());
    }

    @Test
    void verifiesOnlyActiveDoctorsWithinAppointmentRoleScope() throws Exception {
        String admin = login(ADMIN, PASSWORD).get("accessToken").asText();
        String doctorId = create(admin, "appt-doctor", "DOCTOR").get("id").asText();
        String otherDoctorId = create(admin, "appt-other-doctor", "DOCTOR").get("id").asText();
        String assistantId = create(admin, "appt-assistant", "ASSISTANT").get("id").asText();
        create(admin, "appt-nurse", "NURSE");
        String doctor = login("appt-doctor", PASSWORD).get("accessToken").asText();
        String assistant = login("appt-assistant", PASSWORD).get("accessToken").asText();
        String nurse = login("appt-nurse", PASSWORD).get("accessToken").asText();

        String path = "/internal/v1/appointments/doctors/{id}/verification";
        for (String token : List.of(admin, assistant, doctor)) {
            mvc.perform(authorized(get(path, doctorId), token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(doctorId))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.roles[0]").value("DOCTOR"))
                    .andExpect(jsonPath("$.email").doesNotExist());
        }
        mvc.perform(authorized(get(path, otherDoctorId), doctor)).andExpect(status().isForbidden());
        mvc.perform(authorized(get(path, doctorId), nurse)).andExpect(status().isForbidden());
        mvc.perform(get(path, doctorId).secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(authorized(get(path, assistantId), admin)).andExpect(status().isNotFound());
        mvc.perform(authorized(get(path, UUID.randomUUID()), admin)).andExpect(status().isNotFound());
        mvc.perform(authorized(patch(USERS + "/" + doctorId + "/status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"INACTIVE\"}"), admin)).andExpect(status().isOk());
        mvc.perform(authorized(get(path, doctorId), assistant)).andExpect(status().isNotFound());
    }

    @Test
    void provisionsDirectoryUserAndPersistsGuidRolesAndDirectorySessionRevocation() throws Exception {
        String admin = login(ADMIN, PASSWORD).get("accessToken").asText();
        UUID guid = UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        when(directory.findActiveIdentity("sample.ad@example.test")).thenReturn(Optional.of(guid));
        when(directory.authenticate(guid.toString(), password)).thenReturn(true);
        when(directory.isActive(guid.toString())).thenReturn(true, false);

        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("clinic-ad-doctor", password)))
                .andExpect(status().isUnauthorized());
        String route = USERS + "/active-directory";
        String body = directoryUserBody("clinic-ad-doctor");
        mvc.perform(authorized(post(route).contentType(MediaType.APPLICATION_JSON).content(body), admin))
                .andExpect(status().isCreated()).andExpect(header().exists(HttpHeaders.LOCATION))
                .andExpect(jsonPath("$.authProvider").value("ACTIVE_DIRECTORY"))
                .andExpect(jsonPath("$.roles[0]").value("DOCTOR"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT external_id FROM users WHERE username = ?", String.class,
                "clinic-ad-doctor")).isEqualTo(guid.toString());
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE username = ?", String.class,
                "clinic-ad-doctor")).isNull();
        mvc.perform(authorized(post(route).contentType(MediaType.APPLICATION_JSON)
                .content(directoryUserBody("duplicate-ad-doctor")), admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("Directory account is already linked."));
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("clinic-ad-doctor", "incorrect")))
                .andExpect(status().isUnauthorized());

        JsonNode signedIn = login("clinic-ad-doctor", password);
        Jwt access = decoder.decode(signedIn.get("accessToken").asText());
        assertThat(access.getClaimAsStringList("roles")).containsExactly("DOCTOR");
        assertThat(access.getClaimAsStringList("permissions")).containsExactlyInAnyOrder(
                "PATIENT_READ", "PATIENT_APPOINTMENT_CONTEXT", "APPOINTMENT_DOCTOR_VERIFY");
        mvc.perform(authorized(post(route).contentType(MediaType.APPLICATION_JSON).content(body), access.getTokenValue()))
                .andExpect(status().isForbidden());
        JsonNode rotated = read(refresh(signedIn.get("refreshToken").asText()).andExpect(status().isOk()).andReturn());
        refresh(rotated.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        UUID session = sessionId(signedIn);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM sessions WHERE id = ?", Boolean.class,
                session)).isTrue();
        assertThat(jdbc.queryForList("SELECT event_type FROM audit_events WHERE resource_id = ?", String.class,
                session))
                .contains("LOGIN_SUCCESS", "TOKEN_REFRESHED", "SESSION_REVOKED");
    }

    @Test
    void directoryOutageDuringRefreshReturns503WithoutConsumingOrRevokingSession() throws Exception {
        String admin = login(ADMIN, PASSWORD).get("accessToken").asText();
        UUID guid = UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String username = "ad-refresh-" + UUID.randomUUID().toString().substring(0, 8);
        when(directory.findActiveIdentity("sample.ad@example.test")).thenReturn(Optional.of(guid));
        when(directory.authenticate(guid.toString(), password)).thenReturn(true);

        mvc.perform(authorized(post(USERS + "/active-directory").contentType(MediaType.APPLICATION_JSON)
                .content(directoryUserBody(username)), admin)).andExpect(status().isCreated());
        JsonNode signedIn = login(username, password);
        UUID session = sessionId(signedIn);
        String refreshToken = signedIn.get("refreshToken").asText();
        String originalHash = jdbc.queryForObject("SELECT refresh_token_hash FROM sessions WHERE id = ?",
                String.class, session);
        when(directory.isActive(guid.toString()))
                .thenThrow(new DirectoryAuthentication.Unavailable())
                .thenReturn(true);

        refresh(refreshToken).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Directory service is unavailable."));

        assertThat(jdbc.queryForObject("SELECT refresh_token_hash FROM sessions WHERE id = ?", String.class, session))
                .isEqualTo(originalHash);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM sessions WHERE id = ?", Boolean.class,
                session)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumed_refresh_tokens WHERE session_id = ?",
                Long.class, session)).isZero();

        refresh(refreshToken).andExpect(status().isOk());
    }

    private String directoryUserBody(String username) {
        return json.writeValueAsString(Map.of("firstName", "Test", "lastName", "Directory Doctor",
                "email", username + "@example.test", "username", username,
                "directoryAccount", "sample.ad@example.test", "roles", List.of("DOCTOR")));
    }

    @Test
    void rotatesRefreshTokensAndRevokesTheSessionOnConcurrentReuse() throws Exception {
        JsonNode created = login(ADMIN, PASSWORD);
        String token = created.get("refreshToken").asText();
        Jwt access = decoder.decode(created.get("accessToken").asText());
        List<MvcResult> attempts = concurrently(() -> refresh(token).andReturn(), () -> refresh(token).andReturn());
        assertThat(attempts).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 401);
        MvcResult winner = attempts.stream().filter(result -> result.getResponse().getStatus() == 200).findFirst().orElseThrow();
        JsonNode rotated = read(winner);
        assertThat(rotated.get("refreshToken").asText()).isNotEqualTo(token);
        assertThat(decoder.decode(rotated.get("accessToken").asText()).getClaimAsString("sid"))
                .isEqualTo(access.getClaimAsString("sid"));
        refresh(rotated.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumed_refresh_tokens WHERE session_id = ?",
                Long.class, UUID.fromString(access.getClaimAsString("sid")))).isEqualTo(1);
        mvc.perform(authorized(get(USERS), rotated.get("accessToken").asText())).andExpect(status().isOk());
    }

    @Test
    void capsAccessAtSessionExpirationAndRejectsExpiredSessions() throws Exception {
        JsonNode created = login(ADMIN, PASSWORD);
        UUID id = sessionId(created);
        jdbc.update("UPDATE sessions SET expires_at = CURRENT_TIMESTAMP + INTERVAL '1 minute' WHERE id = ?", id);
        JsonNode rotated = read(refresh(created.get("refreshToken").asText()).andExpect(status().isOk()).andReturn());
        Instant accessEnd = decoder.decode(rotated.get("accessToken").asText()).getExpiresAt();
        assertThat(accessEnd).isBeforeOrEqualTo(Instant.parse(rotated.get("sessionExpiresAt").asText()));
        jdbc.update("""
                UPDATE sessions SET created_at = CURRENT_TIMESTAMP - INTERVAL '8 hours',
                    expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?
                """, id);
        refresh(rotated.get("refreshToken").asText()).andExpect(status().isUnauthorized());
    }

    @Test
    void revokesSessionsOnLogoutLogoutAllAndPasswordChanges() throws Exception {
        String admin = login(ADMIN, PASSWORD).get("accessToken").asText();
        create(admin, "password-account", "DOCTOR");
        JsonNode first = login("password-account", PASSWORD);
        JsonNode second = login("password-account", PASSWORD);
        mvc.perform(authorized(post(AUTH + "/logout").header(NATIVE_HEADER, "native"),
                first.get("accessToken").asText())).andExpect(status().isNoContent());
        refresh(first.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        JsonNode third = read(refresh(second.get("refreshToken").asText()).andExpect(status().isOk()).andReturn());
        JsonNode fourth = login("password-account", PASSWORD);
        mvc.perform(authorized(post(AUTH + "/logout-all").header(NATIVE_HEADER, "native"),
                third.get("accessToken").asText())).andExpect(status().isNoContent());
        refresh(third.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        refresh(fourth.get("refreshToken").asText()).andExpect(status().isUnauthorized());

        JsonNode fifth = login("password-account", PASSWORD);
        String newPassword = UUID.randomUUID().toString();
        mvc.perform(authorized(put(USERS + "/me/password").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", PASSWORD, "newPassword", newPassword))),
                fifth.get("accessToken").asText())).andExpect(status().isNoContent());
        refresh(fifth.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("password-account", PASSWORD)))
                .andExpect(status().isUnauthorized());
        login("password-account", newPassword);
    }

    @Test
    void retainsAnActiveAdministratorUnderConcurrentDeactivations() throws Exception {
        String primary = login(ADMIN, PASSWORD).get("accessToken").asText();
        String primaryId = decoder.decode(primary).getSubject();
        String secondaryId = create(primary, "second-admin", "ADMIN").get("id").asText();
        String secondary = login("second-admin", PASSWORD).get("accessToken").asText();

        List<MvcResult> results = concurrently(() -> setStatus(primary, primaryId, "INACTIVE"),
                () -> setStatus(secondary, secondaryId, "INACTIVE"));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        boolean primaryStillActive = results.get(0).getResponse().getStatus() == 409;
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM users u JOIN user_roles ur ON ur.user_id = u.id
                JOIN roles r ON r.id = ur.role_id WHERE r.name = 'ADMIN' AND u.status = 'ACTIVE'
                """, Long.class)).isEqualTo(1);
        String surviving = primaryStillActive ? primary : secondary;
        String survivorId = primaryStillActive ? primaryId : secondaryId;
        mvc.perform(authorized(put(USERS + "/" + survivorId + "/roles").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roles\":[\"DOCTOR\"]}"), surviving)).andExpect(status().isForbidden());
        if (!primaryStillActive) {
            assertThat(setStatus(secondary, primaryId, "ACTIVE").getResponse().getStatus()).isEqualTo(200);
        }
        String restored = primaryStillActive ? primary : login(ADMIN, PASSWORD).get("accessToken").asText();
        if (!primaryStillActive) {
            assertThat(setStatus(restored, secondaryId, "INACTIVE").getResponse().getStatus()).isEqualTo(200);
        }
        mvc.perform(authorized(put(USERS + "/" + secondaryId + "/roles").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roles\":[\"DOCTOR\"]}"), restored)).andExpect(status().isOk());
    }

    @Test
    void retainsAnActiveAdministratorUnderConcurrentRoleRemoval() throws Exception {
        String primary = login(ADMIN, PASSWORD).get("accessToken").asText();
        String primaryId = decoder.decode(primary).getSubject();
        create(primary, "role-race-admin", "ADMIN", "DOCTOR");
        String secondary = login("role-race-admin", PASSWORD).get("accessToken").asText();
        String secondaryId = decoder.decode(secondary).getSubject();
        assertThat(setRoles(primary, primaryId, "ADMIN", "DOCTOR").getResponse().getStatus()).isEqualTo(403);
        assertThat(setRoles(secondary, primaryId, "ADMIN", "DOCTOR").getResponse().getStatus()).isEqualTo(200);
        String refreshedPrimary = login(ADMIN, PASSWORD).get("accessToken").asText();

        List<MvcResult> results = concurrently(() -> setRoles(refreshedPrimary, primaryId, "DOCTOR"),
                () -> setRoles(secondary, secondaryId, "DOCTOR"));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM users u JOIN user_roles ur ON ur.user_id = u.id
                JOIN roles r ON r.id = ur.role_id WHERE r.name = 'ADMIN' AND u.status = 'ACTIVE'
                """, Long.class)).isEqualTo(1);
        boolean primaryStillAdmin = results.get(0).getResponse().getStatus() == 409;
        String removed = primaryStillAdmin ? secondary : refreshedPrimary;
        String removedId = primaryStillAdmin ? secondaryId : primaryId;
        assertThat(setRoles(removed, removedId, "ADMIN", "DOCTOR").getResponse().getStatus()).isEqualTo(401);
        if (!primaryStillAdmin) {
            assertThat(setRoles(secondary, primaryId, "ADMIN").getResponse().getStatus()).isEqualTo(200);
            String restored = login(ADMIN, PASSWORD).get("accessToken").asText();
            assertThat(setRoles(restored, secondaryId, "DOCTOR").getResponse().getStatus()).isEqualTo(200);
        } else {
            assertThat(setRoles(refreshedPrimary, primaryId, "ADMIN").getResponse().getStatus()).isEqualTo(200);
        }
    }

    @Test
    void validatesSignatureExpirationIssuerAndAudience() throws Exception {
        String access = login(ADMIN, PASSWORD).get("accessToken").asText();
        Jwt original = decoder.decode(access);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet base = JwtClaimsSet.builder().claims(claims -> claims.putAll(original.getClaims())).build();
        String badIssuer = sign(JwtClaimsSet.from(base).issuer("urn:unexpected").build(), encoder);
        String badAudience = sign(JwtClaimsSet.from(base).audience(List.of("unexpected")).build(), encoder);
        String expired = sign(JwtClaimsSet.from(base).issuedAt(now.minusSeconds(120)).expiresAt(now.minusSeconds(1)).build(), encoder);
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var key = new com.nimbusds.jose.jwk.RSAKey.Builder((java.security.interfaces.RSAPublicKey) pair.getPublic())
                .privateKey(pair.getPrivate()).build();
        JwtEncoder wrongEncoder = new NimbusJwtEncoder(
                new com.nimbusds.jose.jwk.source.ImmutableJWKSet<>(new com.nimbusds.jose.jwk.JWKSet(key)));
        for (String invalid : List.of(badIssuer, badAudience, expired, sign(base, wrongEncoder))) {
            mvc.perform(authorized(get(USERS), invalid)).andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
        mvc.perform(authorized(get(AUTH + "/me"), access)).andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus").secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(authorized(get("/actuator/prometheus"), access)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("jvm_memory_used_bytes")));
        mvc.perform(authorized(get("/v3/api-docs"), access)).andExpect(status().isForbidden());
        mvc.perform(get(AUTH + "/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value("HTTPS is required."));
    }

    @Test
    void enforcesCsrfCorsAndTransportBindingForBrowserRefresh() throws Exception {
        mvc.perform(options(AUTH + "/login").secure(true).header(HttpHeaders.ORIGIN, ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type,x-csrf-token"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ORIGIN));
        mvc.perform(options(AUTH + "/login").secure(true).header(HttpHeaders.ORIGIN, "https://untrusted.example.test")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
        mvc.perform(options(AUTH + "/login").secure(true).header(HttpHeaders.ORIGIN, ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, NATIVE_HEADER))
                .andExpect(status().isForbidden());

        mvc.perform(post(AUTH + "/login").secure(true).with(remote()).contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(ADMIN, PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody(ADMIN, PASSWORD))
                .header(HttpHeaders.ORIGIN, ORIGIN)).andExpect(status().isForbidden());
        mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody(ADMIN, PASSWORD))
                .header("Sec-Fetch-Site", "same-origin")).andExpect(status().isForbidden());

        MvcResult handshake = mvc.perform(get(AUTH + "/me").secure(true).header(HttpHeaders.ORIGIN, ORIGIN))
                .andExpect(status().isUnauthorized()).andExpect(header().exists(CSRF)).andReturn();
        Cookie csrf = handshake.getResponse().getCookie("__Host-identity-csrf");
        assertThat(csrf).isNotNull();
        String csrfHeader = handshake.getResponse().getHeader(CSRF);

        MvcResult logged = mvc.perform(webRequest(post(AUTH + "/login"), csrfHeader, loginBody(ADMIN, PASSWORD), csrf))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").doesNotExist()).andReturn();
        Cookie browserRefresh = logged.getResponse().getCookie("__Host-identity-refresh");
        assertThat(browserRefresh).isNotNull();
        assertThat(browserRefresh.isHttpOnly()).isTrue();
        assertThat(browserRefresh.getSecure()).isTrue();
        assertThat(browserRefresh.getAttribute("SameSite")).isEqualTo("Strict");
        refresh(browserRefresh.getValue()).andExpect(status().isUnauthorized());

        mvc.perform(post(AUTH + "/refresh").secure(true).with(remote()).cookie(browserRefresh)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(webRequest(post(AUTH + "/refresh"), csrfHeader, "{}", csrf, browserRefresh))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").doesNotExist());

        String nativeToken = login(ADMIN, PASSWORD).get("refreshToken").asText();
        Cookie wrongTransport = new Cookie(browserRefresh.getName(), nativeToken);
        mvc.perform(webRequest(post(AUTH + "/refresh"), csrfHeader, "{}", csrf, wrongTransport))
                .andExpect(status().isUnauthorized());
        refresh(nativeToken).andExpect(status().isOk());
    }

    @Test
    void supportsTheDirectAcademicWebBearerFlowWithoutCookies() throws Exception {
        MvcResult logged = mvc.perform(post(AUTH + "/login").secure(true).with(remote())
                .header(HttpHeaders.ORIGIN, ORIGIN).header("X-Alergoassist-Web-Bearer", "1")
                .contentType(MediaType.APPLICATION_JSON).content(loginBody(ADMIN, PASSWORD)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").isString()).andReturn();
        JsonNode tokens = read(logged);
        String access = tokens.get("accessToken").asText();
        String refresh = tokens.get("refreshToken").asText();

        mvc.perform(post(AUTH + "/refresh").secure(true).with(remote())
                .header(HttpHeaders.ORIGIN, ORIGIN).header("X-Alergoassist-Web-Bearer", "1")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").isString());
        mvc.perform(post(AUTH + "/logout").secure(true).with(remote())
                .header(HttpHeaders.ORIGIN, ORIGIN).header("X-Alergoassist-Web-Bearer", "1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isNoContent()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void rejectsRequestsAboveTheConfiguredRateLimit() throws Exception {
        for (int i = 0; i < settings.rateLimitRequests(); i++) {
            mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody("missing-user", "invalid")))
                    .andExpect(status().isUnauthorized());
        }
        var suppressed = metrics.get("identity.security.audit.suppressed").tag("reason", "rate_limit").counter();
        double before = suppressed.count();
        for (int i = 0; i < 25; i++) {
            mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody(ADMIN, PASSWORD)))
                    .andExpect(status().isTooManyRequests()).andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        }
        assertThat(suppressed.count() - before).isEqualTo(24);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE event_type = 'ACCESS_DENIED'
                AND description = 'Authentication rate limit reached' AND ip_address = CAST(? AS inet)
                """, Long.class, address)).isEqualTo(1);
    }

    @Test
    void boundsAuditWritesForRequestsRejectedBeforeTheAuthenticationRateLimiter() throws Exception {
        var suppressed = metrics.get("identity.security.audit.suppressed").tag("reason", "insecure_http").counter();
        double before = suppressed.count();
        for (int i = 0; i < 80; i++) {
            mvc.perform(post(AUTH + "/login").with(remote()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value("HTTPS is required."));
        }
        assertThat(suppressed.count() - before).isGreaterThanOrEqualTo(16);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events
                WHERE description = 'Insecure HTTP request rejected' AND ip_address = CAST(? AS inet)
                """, Long.class, address)).isBetween(1L, 64L);
    }

    private JsonNode login(String username, String password) throws Exception {
        return read(mvc.perform(nativeRequest(post(AUTH + "/login"), loginBody(username, password)))
                .andExpect(status().isOk()).andReturn());
    }

    private org.springframework.test.web.servlet.ResultActions refresh(String token) throws Exception {
        return mvc.perform(nativeRequest(post(AUTH + "/refresh"), json.writeValueAsString(Map.of("refreshToken", token))));
    }

    private JsonNode create(String access, String username, String... roles) throws Exception {
        return read(mvc.perform(authorized(post(USERS).contentType(MediaType.APPLICATION_JSON)
                .content(userBody(username, List.of(roles))), access)).andExpect(status().isCreated())
                .andExpect(header().exists(HttpHeaders.LOCATION)).andReturn());
    }

    private MvcResult setStatus(String token, String id, String state) throws Exception {
        return mvc.perform(authorized(patch(USERS + "/" + id + "/status").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("status", state))), token)).andReturn();
    }

    private MvcResult setRoles(String token, String id, String... roles) throws Exception {
        return mvc.perform(authorized(put(USERS + "/" + id + "/roles").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("roles", List.of(roles)))), token)).andReturn();
    }

    private String userBody(String username, List<String> roles) {
        return json.writeValueAsString(Map.of("firstName", "Test", "lastName", "Account",
                "email", username.strip() + "@example.test", "username", username, "password", PASSWORD, "roles", roles));
    }

    private String loginBody(String username, String password) {
        return json.writeValueAsString(Map.of("username", username, "password", password));
    }

    private MockHttpServletRequestBuilder nativeRequest(MockHttpServletRequestBuilder builder, String body) {
        return builder.secure(true).with(remote()).header(NATIVE_HEADER, "native")
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private MockHttpServletRequestBuilder webRequest(MockHttpServletRequestBuilder builder, String csrf, String body,
                                                     Cookie... cookies) {
        return builder.with(remote()).header(HttpHeaders.ORIGIN, ORIGIN).header(CSRF, csrf).cookie(cookies)
                .contentType(MediaType.APPLICATION_JSON).content(body).secure(true);
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder, String token) {
        return builder.secure(true).with(remote()).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private RequestPostProcessor remote() {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private UUID sessionId(JsonNode result) {
        return UUID.fromString(decoder.decode(result.get("accessToken").asText()).getClaimAsString("sid"));
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private String sign(JwtClaimsSet claims, JwtEncoder jwtEncoder) {
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
                .getTokenValue();
    }

    private List<MvcResult> concurrently(Callable<MvcResult> first, Callable<MvcResult> second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                start.await();
                return first.call();
            });
            var b = pool.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
    }
}
