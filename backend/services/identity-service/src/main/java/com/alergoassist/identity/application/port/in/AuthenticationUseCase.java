package com.alergoassist.identity.application.port.in;

import com.alergoassist.identity.domain.model.Session.Transport;
import com.alergoassist.identity.domain.model.User;
import java.time.Instant;

public interface AuthenticationUseCase {
    record Tokens(String accessToken, String refreshToken, Instant accessExpiresAt, Instant sessionExpiresAt) {
        @Override
        public String toString() {
            return "Tokens[accessExpiresAt=" + accessExpiresAt + "]";
        }
    }

    Tokens login(String username, String password, Transport transport, RequestInfo request);
    Tokens refresh(String token, Transport transport, RequestInfo request);
    void logout(Actor actor, boolean all, RequestInfo request);
    User me(Actor actor);
}
