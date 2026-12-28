package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.RequestActor;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashSet;
import java.util.UUID;
import org.slf4j.MDC;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PatientRequest extends OncePerRequestFilter {

    public static final String HEADER = "X-Correlation-ID";
    private static final String ATTRIBUTE = PatientRequest.class.getName();
    private static final Logger LOG = LoggerFactory.getLogger(PatientRequest.class);
    private final MeterRegistry metrics;

    PatientRequest(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    public static UUID correlationId(HttpServletRequest request) {
        return (UUID) request.getAttribute(ATTRIBUTE);
    }

    public static RequestActor actor(Jwt jwt, HttpServletRequest request) {
        return new RequestActor(UUID.fromString(jwt.getSubject()), new HashSet<>(jwt.getClaimAsStringList("roles")),
                new HashSet<>(jwt.getClaimAsStringList("permissions")), correlationId(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = parseId(request.getHeader(HEADER));
        request.setAttribute(ATTRIBUTE, id);
        response.setHeader(HEADER, id.toString());
        try (var ignored = MDC.putCloseable("correlation_id", id.toString())) {
            chain.doFilter(request, response);
            if (response.getStatus() >= 400 && "PUT".equals(request.getMethod())
                    && request.getServletPath().matches("/api/v1/patients/[^/]+/assignment")) {
                String status = Integer.toString(response.getStatus());
                metrics.counter("patient.assignment.rejected", "status", status).increment();
                LOG.atInfo().addKeyValue("status", status).log("Patient assignment rejected");
            }
        }
    }

    private UUID parseId(String value) {
        if (value != null && value.length() == 36) {
            try {
                UUID id = UUID.fromString(value);
                if (id.toString().equalsIgnoreCase(value)) {
                    return id;
                }
            } catch (IllegalArgumentException ignored) {
                // Replace malformed values before logging or returning the identifier.
            }
        }
        return UUID.randomUUID();
    }
}
