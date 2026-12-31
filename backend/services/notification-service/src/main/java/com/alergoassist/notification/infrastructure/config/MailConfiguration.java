package com.alergoassist.notification.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.boot.convert.DurationStyle;
import java.net.http.HttpClient;
import java.util.Properties;

@Configuration(proxyBeanMethods = false)
class MailConfiguration {
    @Bean RestClient.Builder notificationRestClientBuilder(NotificationSettings settings) {
        var client = HttpClient.newBuilder().connectTimeout(DurationStyle.detectAndParse(settings.contact().connectTimeout())).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(DurationStyle.detectAndParse(settings.contact().readTimeout()));
        return RestClient.builder().requestFactory(factory);
    }
    @Bean JavaMailSender notificationMailSender(NotificationSettings settings) {
        var mail = settings.mail();
        if (mail.enabled() && mail.auth() && (mail.username().isBlank() || mail.password().isBlank())) {
            throw new IllegalStateException("SMTP authentication requires a username and password.");
        }
        if (mail.enabled() && mail.auth() && !mail.starttls()) {
            throw new IllegalStateException("SMTP authentication requires STARTTLS.");
        }
        var sender = new JavaMailSenderImpl();
        sender.setHost(mail.host());
        sender.setPort(mail.port());
        sender.setUsername(mail.username());
        sender.setPassword(mail.password());
        sender.setDefaultEncoding("UTF-8");
        Properties properties = sender.getJavaMailProperties();
        properties.put("mail.smtp.auth", Boolean.toString(mail.auth()));
        properties.put("mail.smtp.starttls.enable", Boolean.toString(mail.starttls()));
        properties.put("mail.smtp.starttls.required", Boolean.toString(mail.starttls()));
        properties.put("mail.smtp.ssl.checkserveridentity", "true");
        properties.put("mail.smtp.connectiontimeout", timeoutMillis(mail.connectTimeout()));
        properties.put("mail.smtp.timeout", timeoutMillis(mail.readTimeout()));
        properties.put("mail.smtp.writetimeout", timeoutMillis(mail.readTimeout()));
        return sender;
    }

    private static String timeoutMillis(String value) {
        return Long.toString(DurationStyle.detectAndParse(value).toMillis());
    }
}
