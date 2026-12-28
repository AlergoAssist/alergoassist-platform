package com.alergoassist.identity.infrastructure.adapter.out.security;

import com.alergoassist.identity.application.port.out.Credentials;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.User;
import java.util.UUID;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class ArgonCredentials implements Credentials {
    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
    private final String dummyHash = encoder.encode(UUID.randomUUID().toString());
    @Override
    public String encode(String password) {
        return encoder.encode(password);
    }

    @Override
    public boolean matches(User user, String password) {
        if (user != null && user.provider() == AuthProvider.LOCAL) {
            return encoder.matches(password, user.passwordHash());
        }
        encoder.matches(password, dummyHash);
        return false;
    }
}
