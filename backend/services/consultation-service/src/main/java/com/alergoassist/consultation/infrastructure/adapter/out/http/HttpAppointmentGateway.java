package com.alergoassist.consultation.infrastructure.adapter.out.http;

import com.alergoassist.consultation.application.Actor;
import com.alergoassist.consultation.application.port.out.AppointmentGateway;
import com.alergoassist.consultation.domain.ConsultationFailure;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class HttpAppointmentGateway implements AppointmentGateway {
    private final HttpClient client; private final ObjectMapper json; private final URI origin; private final Duration timeout;
    HttpAppointmentGateway(ObjectMapper json, @Value("${consultation.appointment-origin}") String origin,
                           @Value("${consultation.allow-local-http}") boolean local,
                           @Value("${consultation.connect-timeout}") Duration connect,
                           @Value("${consultation.request-timeout}") Duration timeout) {
        this.json=json; this.origin=validate(origin, local); this.timeout=timeout;
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofSeconds(30)) > 0) throw new IllegalArgumentException("Invalid dependency timeout.");
        client=HttpClient.newBuilder().connectTimeout(connect).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    public Appointment get(UUID id, Actor actor) { return request("GET", "/api/v1/appointments/"+id, null, actor, 200); }
    public Appointment changeStatus(UUID id, String status, long version, Actor actor) {
        return request("PATCH", "/api/v1/appointments/"+id+"/status", "{\"status\":\""+status+"\",\"version\":"+version+"}", actor, 200);
    }
    private Appointment request(String method, String path, String body, Actor actor, int expected) {
        try {
            var builder=HttpRequest.newBuilder(origin.resolve(path)).timeout(timeout).header("Authorization", "Bearer "+actor.accessToken()).header("X-Correlation-ID", actor.correlationId().toString()).header("Accept", "application/json");
            if (body != null) builder.header("Content-Type", "application/json");
            var response=client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()!=expected) throw new ConsultationFailure(response.statusCode()==404 ? ConsultationFailure.Kind.NOT_FOUND : ConsultationFailure.Kind.DEPENDENCY, "Appointment dependency rejected the request.");
            return map(json.readTree(response.body()));
        } catch (ConsultationFailure e) { throw e; }
        catch (Exception e) { throw new ConsultationFailure(ConsultationFailure.Kind.DEPENDENCY, "Appointment dependency is unavailable."); }
    }
    private Appointment map(JsonNode n) {
        try { return new Appointment(UUID.fromString(n.path("id").asString()), UUID.fromString(n.path("patientId").asString()), UUID.fromString(n.path("doctorId").asString()), UUID.fromString(n.path("assignmentId").asString()), OffsetDateTime.parse(n.path("startAt").asString()).toInstant(), OffsetDateTime.parse(n.path("endAt").asString()).toInstant(), n.path("status").asString(), n.path("version").asLong()); }
        catch (RuntimeException e) { throw new ConsultationFailure(ConsultationFailure.Kind.DEPENDENCY, "Appointment returned an invalid response."); }
    }
    private static URI validate(String value, boolean local) { var uri=URI.create(value); if (uri.getHost()==null || uri.getUserInfo()!=null || (uri.getPath()!=null && !uri.getPath().isEmpty() && !uri.getPath().equals("/")) || uri.getQuery()!=null || uri.getFragment()!=null || (!"https".equals(uri.getScheme()) && !(local && "http".equals(uri.getScheme()) && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()) || "appointment-service".equals(uri.getHost()))))) throw new IllegalArgumentException("Appointment origin must be a trusted HTTPS origin."); return uri; }
}
