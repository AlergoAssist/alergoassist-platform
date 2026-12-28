package com.alergoassist.appointment.infrastructure.adapter.in.rest;

import com.alergoassist.appointment.application.Actor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.Set;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class AppointmentRequest extends OncePerRequestFilter {

    private static final String HEADER = "X-Correlation-ID";
    private static final String ID = AppointmentRequest.class.getName();

    static UUID correlationId(HttpServletRequest request) {
        return (UUID) request.getAttribute(ID);
    }

    static Actor actor(Jwt jwt, HttpServletRequest request) {
        return new Actor(UUID.fromString(jwt.getSubject()), Set.copyOf(jwt.getClaimAsStringList("roles")),
                correlationId(request), jwt.getTokenValue());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = parse(request.getHeader(HEADER));
        request.setAttribute(ID, id);
        response.setHeader(HEADER, id.toString());
        try (var ignored = MDC.putCloseable("correlation_id", id.toString())) {
            chain.doFilter(request, response);
        }
    }

    private UUID parse(String value) {
        if (value != null && value.length() == 36) {
            try {
                UUID parsed = UUID.fromString(value);
                if (parsed.toString().equalsIgnoreCase(value)) {
                    return parsed;
                }
            } catch (IllegalArgumentException ignored) {
                // Replace malformed values before returning or logging the ID.
            }
        }
        return UUID.randomUUID();
    }
}
