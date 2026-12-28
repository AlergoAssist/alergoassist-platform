package com.alergoassist.identity;

import com.alergoassist.identity.application.port.in.AuthenticationUseCase.Tokens;
import com.alergoassist.identity.application.port.out.TokenIssuer.AccessToken;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import com.alergoassist.identity.infrastructure.adapter.in.rest.IdentityDtos;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenRedactionTests {
    @Test
    void credentialBearingDomainApplicationAndRestObjectsRedactTheirStringRepresentation() {
        String secret = UUID.randomUUID().toString();
        UUID userId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expires = now.plusSeconds(60);
        List<?> credentialObjects = List.of(
                new AccessToken(secret, expires),
                new Tokens(secret, secret, expires, expires),
                new Session(UUID.randomUUID(), userId, secret, Session.Transport.WEB, now, expires, now, null),
                new User(userId, "Test", "User", "test@example.test", "test", secret, AuthProvider.LOCAL,
                        null, UserStatus.ACTIVE, null, now, now, Set.of("DOCTOR")),
                new IdentityDtos.TokenResponse(secret, "Bearer", expires, expires, secret),
                new IdentityDtos.Login("test", secret),
                new IdentityDtos.Refresh(secret),
                new IdentityDtos.CreateUser("Test", "User", "test@example.test", "test", secret, Set.of("DOCTOR")),
                new IdentityDtos.PasswordChange(secret, secret));
        credentialObjects.forEach(value -> assertThat(value.toString()).doesNotContain(secret));
    }
}
