package com.alergoassist.consultation.infrastructure.config;

import java.nio.file.Files; import java.nio.file.Path; import java.security.KeyFactory; import java.security.interfaces.RSAPublicKey; import java.security.spec.X509EncodedKeySpec; import java.time.Clock; import java.time.Duration; import java.util.Base64; import java.util.Collection; import java.util.UUID;
import org.springframework.beans.factory.annotation.Value; import org.springframework.context.annotation.Bean; import org.springframework.context.annotation.Configuration; import org.springframework.security.oauth2.core.*; import org.springframework.security.oauth2.jwt.*; import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;

@Configuration
public class ConsultationJwtConfiguration {
    @Bean Clock consultationClock() { return Clock.systemUTC(); }
    @Bean JwtDecoder consultationJwtDecoder(@Value("${consultation.security.public-key-path}") String path, @Value("${consultation.security.issuer}") String issuer, @Value("${consultation.security.audience}") String audience, Clock clock) {
        if (path.isBlank()) throw new IllegalStateException("Consultation JWT public key is required.");
        NimbusJwtDecoder decoder=NimbusJwtDecoder.withPublicKey(read(path)).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        var timestamp=new JwtTimestampValidator(Duration.ZERO); timestamp.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamp, new JwtIssuerValidator(issuer), jwt -> validateClaims(jwt,audience,clock)));
        return decoder;
    }
    static OAuth2TokenValidatorResult validateClaims(Jwt jwt,String audience,Clock clock) { var now=clock.instant(); var i=jwt.getIssuedAt(); var e=jwt.getExpiresAt(); var c=jwt.getClaims(); boolean ok=jwt.getAudience()!=null&&jwt.getAudience().contains(audience)&&i!=null&&!i.isAfter(now)&&e!=null&&e.isAfter(now)&&e.isAfter(i)&&Duration.between(i,e).compareTo(Duration.ofMinutes(15))<=0&&"access".equals(c.get("token_use"))&&uuid(c.get("sub"))&&uuid(c.get("sid"))&&uuid(c.get("jti"))&&strings(c.get("roles"))&&strings(c.get("permissions")); return ok?OAuth2TokenValidatorResult.success():OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token","Invalid access token claims.",null)); }
    private static boolean uuid(Object value) { try { return value instanceof String s && UUID.fromString(s).toString().equals(s); } catch (IllegalArgumentException e) { return false; } }
    private static boolean strings(Object value) { return value instanceof Collection<?> values && values.stream().allMatch(String.class::isInstance); }
    private static RSAPublicKey read(String path) { try { String pem=Files.readString(Path.of(path)).strip(); String begin="-----BEGIN PUBLIC KEY-----", end="-----END PUBLIC KEY-----"; if(!pem.startsWith(begin)||!pem.endsWith(end))throw new IllegalArgumentException(); byte[] bytes=Base64.getMimeDecoder().decode(pem.substring(begin.length(),pem.length()-end.length())); RSAPublicKey key=(RSAPublicKey)KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(bytes)); if(key.getModulus().bitLength()<2048)throw new IllegalArgumentException(); return key; } catch (Exception e) { throw new IllegalStateException("Consultation JWT requires an X.509 RSA public PEM."); } }
}
