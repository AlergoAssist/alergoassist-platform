
package com.alergoassist.identity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    DynamicPropertyRegistrar identityTestKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();
        Path privateKey = writeKey("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        Path publicKey = writeKey("PUBLIC KEY", keyPair.getPublic().getEncoded());
        return registry -> {
            registry.add("identity.security.private-key-path", privateKey::toString);
            registry.add("identity.security.public-key-path", publicKey::toString);
        };
    }

    private Path writeKey(String label, byte[] key) throws Exception {
        Path path = Files.createTempFile("identity-integration-", ".pem");
        path.toFile().deleteOnExit();
        return Files.writeString(path, "-----BEGIN " + label + "-----\n"
                + Base64.getEncoder().encodeToString(key) + "\n-----END " + label + "-----\n");
    }

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(
                DockerImageName.parse("postgres:16.16"))
                .withDatabaseName("identity_test_db")
                .withUsername("identity_test_user")
                .withPassword("identity_test_password");
    }
}
