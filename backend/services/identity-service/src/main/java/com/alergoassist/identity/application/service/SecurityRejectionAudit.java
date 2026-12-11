package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.domain.model.AuditEventType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class SecurityRejectionAudit {
    private static final Duration WINDOW = Duration.ofMinutes(1);

    public enum Reason {
        INVALID_LOGIN(AuditEventType.LOGIN_FAILED, "Invalid login", 64),
        INVALID_REFRESH(AuditEventType.ACCESS_DENIED, "Invalid refresh request", 64),
        PASSWORD_REJECTED(AuditEventType.ACCESS_DENIED, "Password change rejected", 64),
        OPERATION_DENIED(AuditEventType.ACCESS_DENIED, "Operation denied", 64),
        AUTHORIZATION_OR_CSRF(AuditEventType.ACCESS_DENIED, "Authorization or CSRF check failed", 64),
        BEARER_REJECTED(AuditEventType.ACCESS_DENIED, "Bearer token rejected or required", 64),
        INSECURE_HTTP(AuditEventType.ACCESS_DENIED, "Insecure HTTP request rejected", 64),
        RATE_LIMIT(AuditEventType.ACCESS_DENIED, "Authentication rate limit reached", 1),
        REFRESH_TRANSPORT(AuditEventType.ACCESS_DENIED, "Refresh transport rejected", 64),
        CORS(AuditEventType.ACCESS_DENIED, "CORS check failed", 64);

        private final AuditEventType event;
        private final String description;
        private final int samples;

        Reason(AuditEventType event, String description, int samples) {
            this.event = event;
            this.description = description;
            this.samples = samples;
        }
    }

    private final IdentityAudit audit;
    private final Clock clock;
    private final Map<Reason, Budget> budgets = new EnumMap<>(Reason.class);

    public SecurityRejectionAudit(IdentityAudit audit, Clock clock, MeterRegistry metrics) {
        this.audit = audit;
        this.clock = clock;
        for (Reason reason : Reason.values()) {
            String tag = reason.name().toLowerCase(Locale.ROOT);
            budgets.put(reason, new Budget(reason.samples,
                    metrics.counter("identity.security.rejections", "reason", tag),
                    metrics.counter("identity.security.audit.suppressed", "reason", tag)));
        }
    }

    public void record(Reason reason, UUID actor, String resource, UUID id, RequestInfo request) {
        Budget budget = budgets.get(reason);
        budget.rejections.increment();
        if (budget.acquire(clock.instant())) {
            audit.record(reason.event, actor, resource, id, reason.description, request);
        } else {
            budget.suppressed.increment();
        }
    }

    private static final class Budget {
        private final int limit;
        private final Counter rejections;
        private final Counter suppressed;
        private Instant resetAt = Instant.MIN;
        private int sampled;

        private Budget(int limit, Counter rejections, Counter suppressed) {
            this.limit = limit;
            this.rejections = rejections;
            this.suppressed = suppressed;
        }

        private synchronized boolean acquire(Instant now) {
            if (!now.isBefore(resetAt)) {
                resetAt = now.plus(WINDOW);
                sampled = 0;
            }
            if (sampled >= limit) {
                return false;
            }
            sampled++;
            return true;
        }
    }
}
