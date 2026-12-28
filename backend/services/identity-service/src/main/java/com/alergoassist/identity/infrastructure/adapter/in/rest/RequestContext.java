package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.port.in.RequestInfo;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestContext extends OncePerRequestFilter {
    public static final String HEADER = "X-Correlation-ID";
    private static final String ATTRIBUTE = RequestContext.class.getName();

    public static RequestInfo from(HttpServletRequest request) {
        return (RequestInfo) request.getAttribute(ATTRIBUTE);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = correlationId(request.getHeader(HEADER));
        request.setAttribute(ATTRIBUTE, new RequestInfo(id, request.getRemoteAddr()));
        response.setHeader(HEADER, id.toString());
        try (MDC.MDCCloseable ignored = MDC.putCloseable("correlation_id", id.toString())) {
            chain.doFilter(request, response);
        }
    }

    private UUID correlationId(String incoming) {
        if (incoming != null && incoming.length() == 36) {
            try {
                return UUID.fromString(incoming);
            } catch (IllegalArgumentException ignored) {
                // Replace malformed identifiers before logging or returning them.
            }
        }
        return UUID.randomUUID();
    }
}
