package com.alergoassist.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.alergoassist.notification.application.PatientEmailClient;
import com.alergoassist.notification.infrastructure.config.NotificationSettings;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PatientEmailClientContractTests {
    private static final String IDENTITY = "http://identity.test";
    private static final String PATIENT = "http://patient.test";

    @Test
    void exchangesDedicatedHeadersAndBearerForActiveContact() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(IDENTITY + "/internal/v1/auth/service-token/notification-contact"))
                .andExpect(header("X-Service-Client-Id", "client"))
                .andExpect(header("X-Service-Client-Secret", "secret"))
                .andRespond(withSuccess("{\"accessToken\":\"synthetic-token\"}", MediaType.APPLICATION_JSON));
        var id = UUID.randomUUID();
        server.expect(requestTo(PATIENT + "/internal/v1/notifications/patients/" + id + "/email"))
                .andExpect(header("Authorization", "Bearer synthetic-token"))
                .andRespond(withSuccess("{\"email\":\"synthetic.patient@example.test\"}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).email(id)).isEqualTo("synthetic.patient@example.test");
        server.verify();
    }

    @Test
    void mapsMissingContactToNullWithoutTreatingItAsASuccessfulDelivery() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(IDENTITY + "/internal/v1/auth/service-token/notification-contact"))
                .andRespond(withSuccess("{\"accessToken\":\"synthetic-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(PATIENT + "/internal/v1/notifications/patients/" + UUID.fromString("00000000-0000-0000-0000-000000000404") + "/email"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client(builder).email(UUID.fromString("00000000-0000-0000-0000-000000000404"))).isNull();
        server.verify();
    }

    @Test
    void rejectsUnauthorizedIdentityWithoutCallingPatient() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(IDENTITY + "/internal/v1/auth/service-token/notification-contact"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThat(client(builder).email(UUID.randomUUID())).isNull();
        server.verify();
    }

    private PatientEmailClient client(RestClient.Builder builder) {
        var settings = new NotificationSettings(new NotificationSettings.Dynamodb("", "us-east-1", "notifications", false),
                new NotificationSettings.Security("", "", "", "", "", new String[0]),
                new NotificationSettings.Messaging(false, "", "", "", "", "", "", "", "PLAINTEXT", true),
                new NotificationSettings.Contact(true, PATIENT, IDENTITY, "client", "secret", "100ms", "200ms"),
                new NotificationSettings.Mail(false, "localhost", 1025, "no-reply@example.test", 3, "", "", false, false, "5s", "10s", ""));
        return new PatientEmailClient(settings, builder);
    }
}
