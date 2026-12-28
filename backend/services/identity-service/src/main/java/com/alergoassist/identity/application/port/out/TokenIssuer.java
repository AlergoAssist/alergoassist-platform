package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.domain.model.Session;
import com.alergoassist.identity.domain.model.User;
import java.time.Instant;
import java.util.Set;

public interface TokenIssuer {
    record AccessToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "AccessToken[expiresAt=" + expiresAt + "]";
        }
    }

    AccessToken issue(User user, Session session, Set<String> permissions, Instant now);
    String newRefreshToken();
    String hashRefreshToken(String token);
}
