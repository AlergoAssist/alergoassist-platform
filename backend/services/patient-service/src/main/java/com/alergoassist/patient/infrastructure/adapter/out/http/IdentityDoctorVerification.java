package com.alergoassist.patient.infrastructure.adapter.out.http;

import com.alergoassist.patient.application.PatientFailure;
import com.alergoassist.patient.application.PatientFailure.Kind;
import com.alergoassist.patient.application.port.out.DoctorVerification;
import com.alergoassist.patient.infrastructure.config.PatientIntegrationConfiguration;
import com.alergoassist.patient.infrastructure.config.PatientIntegrationConfiguration.Identity;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.io.CloseMode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class IdentityDoctorVerification implements DoctorVerification {

    private static final int MAX_RESPONSE_BYTES = 8192;

    private final CloseableHttpClient client;
    private final URI base;
    private final ObjectMapper json;
    private final MeterRegistry metrics;

    IdentityDoctorVerification(Identity settings, CloseableHttpClient client,
            ObjectMapper json, MeterRegistry metrics) {
        this.base = PatientIntegrationConfiguration.trustedUri(settings.baseUrl(), settings.allowLocalHttp(),
                "identity-service", "PATIENT_IDENTITY_BASE_URL");
        if (!base.getPath().isEmpty() && !"/".equals(base.getPath())) {
            throw new IllegalArgumentException("PATIENT_IDENTITY_BASE_URL must specify an origin.");
        }
        this.client = client;
        this.json = json;
        this.metrics = metrics;
    }

    @Override
    public void requireEligible(UUID doctorId, String accessToken, UUID correlationId) {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "eligible";
        try {
            var request = new HttpGet(base.resolve("/internal/v1/users/" + doctorId + "/verification"));
            request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
            request.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
            request.setHeader("X-Correlation-ID", correlationId.toString());
            var response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            try {
                verify(doctorId, response);
            } finally {
                // Discard unread bytes after a rejected status or payload without draining the upstream body.
                response.close(CloseMode.IMMEDIATE);
            }
        } catch (IOException failure) {
            outcome = "unavailable";
            throw unavailable();
        } catch (PatientFailure failure) {
            outcome = failure.kind().name().toLowerCase(Locale.ROOT);
            throw failure;
        } finally {
            sample.stop(metrics.timer("patient.identity.verification", "outcome", outcome));
        }
    }

    private void verify(UUID doctorId, ClassicHttpResponse response) throws IOException {
        int status = response.getCode();
        switch (status) {
            case 200 -> verifyBody(doctorId, response);
            case 401 -> throw new PatientFailure(Kind.UNAUTHENTICATED, "Identity rejected authentication.");
            case 403 -> throw new PatientFailure(Kind.FORBIDDEN, "Identity rejected authorization.");
            case 404 -> throw ineligible();
            default -> {
                if (status == 429 || (status >= 500 && status < 600)) {
                    throw unavailable();
                }
                throw badResponse();
            }
        }
    }

    private void verifyBody(UUID doctorId, ClassicHttpResponse response) throws IOException {
        JsonNode payload;
        try {
            var contentType = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            var entity = response.getEntity();
            if (entity == null || contentType == null
                    || !MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(contentType.getValue()))) {
                throw badResponse();
            }
            byte[] body = entity.getContent().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (body.length > MAX_RESPONSE_BYTES) {
                throw badResponse();
            }
            payload = json.readTree(body);
        } catch (JacksonException | IllegalArgumentException failure) {
            throw badResponse();
        }
        if (payload == null || !payload.isObject() || !payload.path("id").isString()
                || !doctorId.toString().equalsIgnoreCase(payload.path("id").asString())
                || !payload.path("status").isString() || !payload.path("roles").isArray()) {
            throw badResponse();
        }
        String status = payload.path("status").asString();
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw badResponse();
        }
        boolean doctor = false;
        for (JsonNode role : payload.path("roles")) {
            if (!role.isString()) {
                throw badResponse();
            }
            doctor |= "DOCTOR".equals(role.asString());
        }
        if (!"ACTIVE".equals(status) || !doctor) {
            throw ineligible();
        }
    }

    private PatientFailure unavailable() {
        return new PatientFailure(Kind.UNAVAILABLE, "Identity verification is temporarily unavailable.");
    }

    private PatientFailure badResponse() {
        return new PatientFailure(Kind.BAD_GATEWAY, "Identity returned an invalid verification response.");
    }

    private PatientFailure ineligible() {
        return new PatientFailure(Kind.INELIGIBLE, "Doctor is not eligible for assignment.");
    }
}
