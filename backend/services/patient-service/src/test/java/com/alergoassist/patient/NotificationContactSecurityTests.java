package com.alergoassist.patient;

import static com.alergoassist.patient.PatientTestConfiguration.contactToken;
import static com.alergoassist.patient.PatientTestConfiguration.token;
import static org.assertj.core.api.Assertions.assertThat;

import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.application.RequestActor;
import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(PatientTestConfiguration.class)
class NotificationContactSecurityTests {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final UUID ASSISTANT = UUID.randomUUID();

    @LocalServerPort
    private int port;

    @Autowired
    private PatientService patients;

    @Test
    void onlyDedicatedServiceTokenCanReadActivePatientEmail() throws Exception {
        String email = "contact-" + UUID.randomUUID() + "@example.test";
        UUID patientId = register(email);

        var allowed = get(patientId, "Bearer " + contactToken(true));
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(allowed.body()).isEqualTo("{\"email\":\"" + email + "\"}");

        assertThat(get(patientId, "Bearer " + contactToken(false)).statusCode()).isEqualTo(401);
        assertThat(get(patientId, "Bearer " + token(ASSISTANT, List.of("ASSISTANT"), List.of("PATIENT_READ"))).statusCode())
                .isEqualTo(401);
        assertThat(get(patientId, null).statusCode()).isEqualTo(401);
        assertThat(get(UUID.randomUUID(), "Bearer " + contactToken(true)).statusCode()).isEqualTo(404);
    }

    @Test
    void inactivePatientAndMissingEmailAreNotDeliverable() throws Exception {
        UUID inactive = register("inactive-" + UUID.randomUUID() + "@example.test");
        patients.changeStatus(inactive, com.alergoassist.patient.domain.model.PatientStatus.INACTIVE,
                "Synthetic test", 0L, new RequestActor(ASSISTANT, Set.of("ASSISTANT"), Set.of("PATIENT_UPDATE"), UUID.randomUUID()));
        assertThat(get(inactive, "Bearer " + contactToken(true)).statusCode()).isEqualTo(404);

        UUID missingEmail = register(null);
        assertThat(get(missingEmail, "Bearer " + contactToken(true)).statusCode()).isEqualTo(404);
    }

    private UUID register(String email) {
        var details = new PatientDetails(DocumentType.OTHER, "DOC-" + UUID.randomUUID().toString().substring(0, 12), "Synthetic", "Contact",
                LocalDate.of(1990, 1, 1), PatientSex.UNKNOWN, email, null, "Synthetic address", null, null, null, null);
        return patients.register(details, new RequestActor(ASSISTANT, Set.of("ASSISTANT"), Set.of("PATIENT_CREATE"), UUID.randomUUID()))
                .patient().id();
    }

    private HttpResponse<String> get(UUID patientId, String authorization) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/internal/v1/notifications/patients/" + patientId + "/email"))
                .header("Authorization", authorization == null ? "" : authorization).GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
