package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.domain.model.User;

public interface Credentials {
    String encode(String password);
    boolean matches(User user, String password);
}
