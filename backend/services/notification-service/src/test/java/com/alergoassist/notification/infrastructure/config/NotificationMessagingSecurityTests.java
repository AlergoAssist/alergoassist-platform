package com.alergoassist.notification.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class NotificationMessagingSecurityTests {

    @Test
    void rejectsKafkaPlaintextUnlessLocalModeIsExplicit() {
        var configuration = new NotificationMessagingConfiguration();
        var settings = settings("PLAINTEXT", false, "amqp://rabbit:5672");

        assertThatThrownBy(() -> configuration.notificationKafkaConsumerFactory(settings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Kafka requires SSL");
    }

    @Test
    void rejectsRabbitPlaintextUnlessLocalModeIsExplicit() {
        var configuration = new NotificationMessagingConfiguration();
        var settings = settings("SSL", false, "amqp://rabbit:5672");

        assertThatThrownBy(() -> configuration.notificationRabbitConnectionFactory(settings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RabbitMQ requires amqps");
    }

    @Test
    void permitsExplicitLocalPlaintextOnly() {
        var configuration = new NotificationMessagingConfiguration();
        var settings = settings("PLAINTEXT", true, "amqp://rabbit:5672");

        assertThatCode(() -> configuration.notificationKafkaConsumerFactory(settings)).doesNotThrowAnyException();
        assertThatCode(() -> configuration.notificationRabbitConnectionFactory(settings)).doesNotThrowAnyException();
    }

    private static NotificationSettings settings(String protocol, boolean allowPlaintext, String rabbitUri) {
        return new NotificationSettings(
                new NotificationSettings.Dynamodb("", "us-east-1", "notifications", false),
                new NotificationSettings.Security("", "", "", "", "", new String[0]),
                new NotificationSettings.Messaging(false, "kafka:9092", "topic", "group", rabbitUri, "", "key", "queue",
                        protocol, allowPlaintext),
                new NotificationSettings.Contact(false, "", "", "", "", "1s", "2s"),
                new NotificationSettings.Mail(false, "localhost", 1025, "no-reply@example.test", 3, "", "", false, false, "5s", "10s", ""));
    }
}
