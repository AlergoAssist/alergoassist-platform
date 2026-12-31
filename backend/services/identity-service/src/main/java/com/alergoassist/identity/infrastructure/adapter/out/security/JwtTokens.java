package com.alergoassist.identity.infrastructure.adapter.out.security;

import com.alergoassist.identity.application.port.out.TokenIssuer;
import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.infrastructure.config.IdentitySettings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

@Component
public class JwtTokens implements TokenIssuer {
    private static final Duration ACCESS_DURATION = Duration.ofMinutes(15);
    private static final Duration SERVICE_DURATION = Duration.ofMinutes(5);
    private final SecureRandom random = new SecureRandom();
    private final JwtEncoder encoder;
    private final IdentitySettings settings;

    public JwtTokens(JwtEncoder encoder, IdentitySettings settings) {
        this.encoder = encoder;
        this.settings = settings;
    }

    @Override
    public AccessToken issue(User user, Session session, Set<String> permissions, Instant now) {
        Instant expiration = now.plus(ACCESS_DURATION);
        if (session.expiresAt().isBefore(expiration)) {
            expiration = session.expiresAt();
        }
        expiration = expiration.truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(settings.issuer())
                .audience(List.of(settings.audience())).subject(user.id().toString())
                .id(UUID.randomUUID().toString()).issuedAt(now.truncatedTo(ChronoUnit.SECONDS))
                .expiresAt(expiration).claim("roles", user.roles().stream().sorted().toList())
                .claim("permissions", permissions.stream().sorted().toList())
                .claim("sid", session.id().toString()).claim("token_use", "access").build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
        return new AccessToken(encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(), expiration);
    }

    public AccessToken issueServiceToken(String principalId, String audience, Instant now) {
        return issueServiceToken(principalId, audience, "NOTIFICATION_EVENT_WRITE", now);
    }

    public AccessToken issueServiceToken(String principalId, String audience, String permission, Instant now) {
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        Instant expiration = issuedAt.plus(SERVICE_DURATION);
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(settings.issuer()).audience(List.of(audience))
                .subject(principalId).id(UUID.randomUUID().toString()).issuedAt(issuedAt).expiresAt(expiration)
                .claim("roles", List.of()).claim("permissions", List.of(permission))
                .claim("sid", principalId).claim("token_use", "service").build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
        return new AccessToken(encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(), expiration);
    }

    @Override
    public String newRefreshToken() {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
    }

    @Override
    public String hashRefreshToken(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }
}
