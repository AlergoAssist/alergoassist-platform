package com.alergoassist.appointment.infrastructure.adapter.out.http;

import com.alergoassist.appointment.application.Actor;
import com.alergoassist.appointment.application.port.out.Eligibility;
import com.alergoassist.appointment.domain.AppointmentFailure;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.*;

@Component
class HttpEligibility implements Eligibility {

    private static final int MAX_BODY = 8192;
    private static final String PATIENTS = "/internal/v1/appointments/patients/";
    private final HttpClient client;
    private final ObjectMapper json;
    private final URI patient;
    private final URI identity;
    private final Duration timeout;

    HttpEligibility(ObjectMapper json,
                    @Value("${appointment.dependencies.patient-origin}") String patient,
                    @Value("${appointment.dependencies.identity-origin}") String identity,
                    @Value("${appointment.dependencies.allow-local-http}") boolean local,
                    @Value("${appointment.dependencies.connect-timeout}") Duration connectTimeout,
                    @Value("${appointment.dependencies.request-timeout}") Duration requestTimeout) {
        this.json = json;
        this.patient = origin(patient, "patient-service", local);
        this.identity = origin(identity, "identity-service", local);
        this.timeout = requestTimeout;
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        if (requestTimeout.isNegative() || requestTimeout.isZero() || requestTimeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Set a positive dependency timeout of at most 30 seconds.");
        }
    }

    @Override
    public PatientAssignment currentAssignment(UUID patientId, Actor actor) {
        JsonNode data = read(patient, PATIENTS + patientId, actor, 200, "The patient has no eligible current assignment.");
        if (!patientId.equals(uuid(data, "patientId")) || !"ACTIVE".equals(data.path("patientStatus").asString())) {
            throw invalidResponse();
        }
        return new PatientAssignment(uuid(data, "doctorId"), uuid(data, "assignmentId"));
    }

    @Override
    public PatientOptions searchPatients(String search, int page, Actor actor) {
        String query = "/internal/v1/appointments/patients?page=" + page + "&size=20&search="
                + URLEncoder.encode(search, StandardCharsets.UTF_8);
        JsonNode data = read(patient, query, actor, 200, "No eligible patients found.", 65_536);
        JsonNode content = data.path("content");
        if (!content.isArray() || content.size() > 20 || data.path("page").asInt(-1) != page
                || data.path("size").asInt(-1) != 20) {
            throw invalidResponse();
        }
        List<PatientOption> results = new ArrayList<>();
        for (JsonNode item : content) {
            results.add(new PatientOption(uuid(item, "patientId"), name(item, "firstName"),
                    name(item, "lastName"), uuid(item, "doctorId")));
        }
        long total = data.path("totalElements").asLong(-1);
        long pages = data.path("totalPages").asLong(-1);
        long expectedPages = total < 0 ? -1 : Math.ceilDiv(total, 20);
        if (total < results.size() || pages != expectedPages) {
            throw invalidResponse();
        }
        return new PatientOptions(List.copyOf(results), page, 20, total, pages);
    }

    @Override
    public PatientName patientName(UUID patientId, Actor actor) {
        JsonNode data = read(patient, PATIENTS + patientId + "/display-name", actor, 200, "Patient name unavailable.");
        if (!patientId.equals(uuid(data, "patientId"))) {
            throw invalidResponse();
        }
        return new PatientName(patientId, name(data, "firstName"), name(data, "lastName"));
    }

    @Override
    public void requireActivePatient(UUID patientId, Actor actor) {
        read(patient, PATIENTS + patientId + "/rescheduling-eligibility", actor, 204,
                "The patient is not eligible for rescheduling.");
    }

    @Override
    public void requireActiveDoctor(UUID doctorId, Actor actor) {
        JsonNode data = read(identity, "/internal/v1/appointments/doctors/" + doctorId + "/verification", actor,
                200, "The doctor is not active.");
        if (!doctorId.equals(uuid(data, "id")) || !"ACTIVE".equals(data.path("status").asString())
                || !data.path("roles").isArray() || data.path("roles").size() != 1
                || !"DOCTOR".equals(data.path("roles").get(0).asString())) {
            throw invalidResponse();
        }
    }

    @Override
    public DoctorName doctorName(UUID doctorId, Actor actor) {
        JsonNode data = read(identity, "/internal/v1/appointments/doctors/" + doctorId + "/verification", actor,
                200, "The doctor is not active.");
        if (!doctorId.equals(uuid(data, "id")) || !"ACTIVE".equals(data.path("status").asString())) throw invalidResponse();
        return new DoctorName(doctorId, name(data, "firstName"), name(data, "lastName"));
    }

    private JsonNode read(URI origin, String path, Actor actor, int expected, String ineligible) {
        return read(origin, path, actor, expected, ineligible, MAX_BODY);
    }

    private JsonNode read(URI origin, String path, Actor actor, int expected, String ineligible, int maxBytes) {
        if (origin == null) {
            throw unavailable();
        }
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(timeout)
                .header("Accept", "application/json").header("Authorization", "Bearer " + actor.accessToken())
                .header("X-Correlation-ID", actor.correlationId().toString()).GET().build();
        var pending = client.sendAsync(request, response -> response.statusCode() == 200
                ? new LimitedBody(maxBytes) : BodySubscribers.replacing(null));
        HttpResponse<byte[]> response;
        try {
            response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            pending.cancel(true);
            throw unavailable();
        } catch (InterruptedException failure) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof BodyLimitExceeded) {
                throw invalidResponse();
            }
            throw unavailable();
        }

        int status = response.statusCode();
        if (status == expected) {
            return expected == 204 ? null : parse(response);
        }
        if (status == 404) {
            throw new AppointmentFailure(INELIGIBLE, ineligible);
        }
        if (status == 403) {
            throw new AppointmentFailure(FORBIDDEN, "The dependency rejected the requested scope.");
        }
        if (status == 429 || status >= 500) {
            throw unavailable();
        }
        throw invalidResponse();
    }

    private String name(JsonNode data, String field) {
        if (!data.path(field).isString()) {
            throw invalidResponse();
        }
        return data.path(field).asString();
    }

    private JsonNode parse(HttpResponse<byte[]> response) {
        try {
            String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
            if ("application/json".equalsIgnoreCase(type)) {
                JsonNode payload = json.readTree(response.body());
                if (payload != null && payload.isObject()) {
                    return payload;
                }
            }
        } catch (tools.jackson.core.JacksonException failure) {
            throw invalidResponse();
        }
        throw invalidResponse();
    }

    private UUID uuid(JsonNode data, String field) {
        String value = data.path(field).asString();
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException failure) {
            throw invalidResponse();
        }
        throw invalidResponse();
    }

    private URI origin(String value, String localService, boolean allowLocal) {
        if (value.isBlank()) {
            return null;
        }
        URI uri = URI.create(value);
        String host = uri.getHost();
        boolean local = allowLocal && host != null && Set.of("localhost", "127.0.0.1", "[::1]", localService)
                .contains(host.toLowerCase(java.util.Locale.ROOT));
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || (!uri.getPath().isEmpty() && !uri.getPath().equals("/"))
                || !("https".equalsIgnoreCase(uri.getScheme()) || (local && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("An Appointment dependency must be a trusted HTTPS or explicit local origin.");
        }
        return uri;
    }

    private AppointmentFailure invalidResponse() {
        return new AppointmentFailure(BAD_GATEWAY, "The dependency returned an invalid response.");
    }

    private AppointmentFailure unavailable() {
        return new AppointmentFailure(UNAVAILABLE, "The dependency is temporarily unavailable.");
    }

    private static final class BodyLimitExceeded extends RuntimeException {}

    private static final class LimitedBody implements BodySubscriber<byte[]> {

        private final BodySubscriber<byte[]> delegate = BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long received;
        private final int maxBytes;

        LimitedBody(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            received += buffers.stream().mapToLong(ByteBuffer::remaining).sum();
            if (received > maxBytes) {
                delegate.onError(new BodyLimitExceeded());
                subscription.cancel();
            } else {
                delegate.onNext(buffers);
            }
        }

        @Override
        public void onError(Throwable failure) {
            delegate.onError(failure);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }
}
