package com.alergoassist.identity.infrastructure.config;

import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.in.UserManagementUseCase;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.domain.exception.IdentityException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "identity.bootstrap.enabled", havingValue = "true")
public class AdministratorBootstrap implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(AdministratorBootstrap.class);
    private final UserManagementUseCase identity;
    private final Environment environment;

    public AdministratorBootstrap(UserManagementUseCase identity, Environment environment) {
        this.identity = identity;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        var profile = new Profile(environment.getRequiredProperty("identity.bootstrap.first-name"),
                environment.getRequiredProperty("identity.bootstrap.last-name"),
                environment.getRequiredProperty("identity.bootstrap.email"),
                environment.getRequiredProperty("identity.bootstrap.username"));
        Path secret = Path.of(environment.getRequiredProperty("identity.bootstrap.password-file"));
        if (Files.size(secret) > 512) {
            throw new IllegalStateException("The bootstrap password file exceeds the size limit.");
        }
        String password = Files.readString(secret).replaceFirst("\\R\\z", "");
        try {
            boolean created = identity.bootstrap(profile, password, new RequestInfo(UUID.randomUUID(), null));
            LOG.info(created ? "Initial administrator created" : "Administrator bootstrap found existing users");
        } catch (IdentityException exception) {
            throw new IllegalStateException("Invalid administrator bootstrap configuration.");
        }
    }
}
