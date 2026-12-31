package com.alergoassist.notification.infrastructure.config;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alergoassist.notification.application.NotificationApplicationService;
import com.alergoassist.notification.application.NotificationRepository;
import com.alergoassist.notification.domain.Notification;
import com.alergoassist.notification.domain.NotificationChannel;
import com.alergoassist.notification.NotificationServiceApplication;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(classes = NotificationServiceApplication.class)
class NotificationHttpSecurityTests {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID NOTIFICATION_ID = UUID.randomUUID();
    private static final String ISSUER = "urn:test:identity";
    private static final String AUDIENCE = "alergoassist-api";
    private static final String SERVICE_AUDIENCE = "alergoassist-notifications-internal";
    private static KeyPair keyPair;
    private static Path publicKey;

    @org.springframework.beans.factory.annotation.Autowired WebApplicationContext context;
    private MockMvc mvc;
    @MockitoBean NotificationApplicationService service;

    @BeforeEach
    void setUpMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @DynamicPropertySource
    static void keyMaterial(DynamicPropertyRegistry registry) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        publicKey = Files.createTempFile("notification-test-", ".pem");
        Files.writeString(publicKey, pem((RSAPublicKey) keyPair.getPublic()), StandardCharsets.US_ASCII);
        registry.add("notification.security.public-key-path", publicKey::toString);
        registry.add("notification.security.issuer", () -> ISSUER);
        registry.add("notification.security.audience", () -> AUDIENCE);
        registry.add("notification.security.service-audience", () -> SERVICE_AUDIENCE);
        registry.add("notification.security.service-principal-id", OWNER::toString);
        registry.add("notification.security.allowed-origins", () -> "http://localhost:5173");
    }

    @AfterAll
    static void removeKeyMaterial() throws Exception {
        Files.deleteIfExists(publicKey);
    }

    @Test
    void resourceServerRejectsBadSignatureIssuerAudienceAndExpiry() throws Exception {
        var path = "/api/v1/notifications/" + NOTIFICATION_ID;
        when(service.get(eq(OWNER), eq(NOTIFICATION_ID))).thenReturn(notification(OWNER));
        mvc.perform(get(path).header("Authorization", bearer(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), keyPair)))).andExpect(status().isOk());
        mvc.perform(get(path).header("Authorization", bearer(serviceToken(true)))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), otherKeyPair())))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(token("wrong-issuer", AUDIENCE, Instant.now().plusSeconds(300), keyPair)))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(token(ISSUER, "wrong-audience", Instant.now().plusSeconds(300), keyPair)))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(token(ISSUER, AUDIENCE, Instant.now().minusSeconds(30), keyPair)))).andExpect(status().isUnauthorized());
    }

    @Test
    void httpEndpointsUseOwnerSubjectAndInternalPermission() throws Exception {
        var notification = new Notification(NOTIFICATION_ID, OWNER, "APPOINTMENT", NotificationChannel.IN_APP,
                "Title", "Body", Instant.now(), null, "key");
        when(service.get(eq(OWNER), eq(NOTIFICATION_ID))).thenReturn(notification);
        when(service.get(eq(OTHER), eq(NOTIFICATION_ID))).thenThrow(new NotificationApplicationService.NotificationNotFound());
        when(service.receive(eq("key"), eq(OWNER), eq("APPOINTMENT"), eq(NotificationChannel.IN_APP), eq("Title"), eq("Body")))
                .thenReturn(new NotificationRepository.SaveResult(notification, true));

        mvc.perform(get("/api/v1/notifications/" + NOTIFICATION_ID).header("Authorization", bearer(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), keyPair, OWNER))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/notifications/" + NOTIFICATION_ID).header("Authorization", bearer(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), keyPair, OTHER))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/internal/v1/notifications/events").contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\":\"key\",\"recipientId\":\"" + OWNER + "\",\"type\":\"APPOINTMENT\",\"channel\":\"IN_APP\",\"title\":\"Title\",\"body\":\"Body\"}")
                .header("Authorization", bearer(serviceToken(false))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/notifications/events").contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\":\"key\",\"recipientId\":\"" + OWNER + "\",\"type\":\"APPOINTMENT\",\"channel\":\"IN_APP\",\"title\":\"Title\",\"body\":\"Body\"}")
                .header("Authorization", bearer(serviceToken(true))))
                .andExpect(status().isAccepted());
    }

    private static String bearer(String token) { return "Bearer " + token; }

    private static String token(String issuer, String audience, Instant expires, KeyPair keys) throws JOSEException {
        return token(issuer, audience, expires, keys, OWNER, false, "access");
    }

    private static String token(String issuer, String audience, Instant expires, KeyPair keys, UUID subject) throws JOSEException {
        return token(issuer, audience, expires, keys, subject, false, "access");
    }

    private static String token(String issuer, String audience, Instant expires, KeyPair keys, UUID subject, boolean permission) throws JOSEException {
        return token(issuer, audience, expires, keys, subject, permission, "access");
    }

    private static String serviceToken(boolean permission) throws JOSEException {
        return token(ISSUER, SERVICE_AUDIENCE, Instant.now().plusSeconds(300), keyPair, OWNER, permission, "service");
    }

    private static String token(String issuer, String audience, Instant expires, KeyPair keys, UUID subject,
                                boolean permission, String tokenUse) throws JOSEException {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject.toString())
                .issueTime(java.util.Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(java.util.Date.from(expires)).claim("token_use", tokenUse)
                .claim("jti", UUID.randomUUID().toString()).claim("sid", "service".equals(tokenUse) ? subject.toString() : UUID.randomUUID().toString())
                .claim("roles", "service".equals(tokenUse) ? List.of() : List.of("USER"))
                .claim("permissions", permission ? List.of("NOTIFICATION_EVENT_WRITE") : List.of()).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("JWT")).build(), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) keys.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair otherKeyPair() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String pem(RSAPublicKey key) {
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(key.getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    private static Notification notification(UUID recipient) {
        return new Notification(NOTIFICATION_ID, recipient, "APPOINTMENT", NotificationChannel.IN_APP,
                "Title", "Body", Instant.now(), null, "key");
    }

}
