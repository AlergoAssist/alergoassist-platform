package com.alergoassist.notification.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("notification")
public record NotificationSettings(Dynamodb dynamodb, Security security, Messaging messaging, Contact contact, Mail mail) {
    public record Dynamodb(String endpoint, String region, String tableName, boolean autoCreateTable) {}
    public record Security(String publicKeyPath, String issuer, String audience, String serviceAudience,
                           String servicePrincipalId, String[] allowedOrigins) {}
    public record Messaging(boolean enabled, String kafkaBootstrap, String kafkaTopic, String kafkaGroup,
                            String rabbitUri, String rabbitExchange, String rabbitRoutingKey, String rabbitQueue,
                            String kafkaProtocol, boolean allowPlaintext) {}
    public record Contact(boolean enabled, String patientBaseUrl, String identityBaseUrl, String clientId, String clientSecret,
                          String connectTimeout, String readTimeout) {}
    public record Mail(boolean enabled, String host, int port, String from, int maxAttempts,
                       String username, String password, boolean auth, boolean starttls,
                       String connectTimeout, String readTimeout, String allowedRecipient) {
        @Override public String toString() {
            return "Mail[enabled=%s, host=%s, port=%d, from=%s, maxAttempts=%d, username=%s, auth=%s, starttls=%s, connectTimeout=%s, readTimeout=%s, allowedRecipient=%s]"
                    .formatted(enabled, host, port, from, maxAttempts, username, auth, starttls,
                            connectTimeout, readTimeout, allowedRecipient);
        }
    }
}
