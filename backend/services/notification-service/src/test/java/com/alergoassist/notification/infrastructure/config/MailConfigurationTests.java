package com.alergoassist.notification.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class MailConfigurationTests {
    private final MailConfiguration configuration = new MailConfiguration();

    @Test
    void configuresAuthenticatedStarttlsSmtpWithBoundedTimeouts() {
        var sender = (JavaMailSenderImpl) configuration.notificationMailSender(settings(true, true, true, "smtp-user", "synthetic-password"));

        assertThat(sender.getHost()).isEqualTo("smtp.gmail.com");
        assertThat(sender.getPort()).isEqualTo(587);
        assertThat(sender.getUsername()).isEqualTo("smtp-user");
        assertThat(sender.getPassword()).isEqualTo("synthetic-password");
        assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.auth", "true")
                .containsEntry("mail.smtp.starttls.enable", "true")
                .containsEntry("mail.smtp.starttls.required", "true")
                .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                .containsEntry("mail.smtp.connectiontimeout", "5000")
                .containsEntry("mail.smtp.timeout", "10000");
    }

    @Test
    void rejectsEnabledAuthenticatedSmtpWithoutCredentialsOrStarttls() {
        assertThatThrownBy(() -> configuration.notificationMailSender(settings(true, true, true, "", "")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> configuration.notificationMailSender(settings(true, true, false, "user", "password")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void doesNotExposeSmtpPasswordInSettingsText() {
        assertThat(settings(true, true, true, "user", "synthetic-password").toString())
                .doesNotContain("synthetic-password");
    }

    private static NotificationSettings settings(boolean enabled, boolean auth, boolean starttls,
                                                String username, String password) {
        return new NotificationSettings(new NotificationSettings.Dynamodb("", "us-east-1", "notifications", false),
                new NotificationSettings.Security("", "", "", "", "", new String[0]),
                new NotificationSettings.Messaging(false, "", "", "", "", "", "", "", "PLAINTEXT", true),
                new NotificationSettings.Contact(false, "", "", "", "", "1s", "2s"),
                new NotificationSettings.Mail(enabled, "smtp.gmail.com", 587, "test@example.test", 3,
                        username, password, auth, starttls, "5s", "10s", "test@example.test"));
    }
}
