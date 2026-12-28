package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.RequestInfo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason.RATE_LIMIT;
import static com.alergoassist.identity.domain.model.AuditEventType.ACCESS_DENIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SecurityRejectionAuditTests {
    @Test
    void samplesOncePerWindowAcrossAddressesAndCountsSuppressedEvents() {
        var clock = mock(Clock.class);
        var audit = mock(IdentityAudit.class);
        var now = Instant.parse("2026-01-01T00:00:00Z");
        var first = new RequestInfo(UUID.randomUUID(), "192.0.2.1");
        var second = new RequestInfo(UUID.randomUUID(), "192.0.2.2");
        when(clock.instant()).thenReturn(now, now, now.plusSeconds(60));

        var registry = new SimpleMeterRegistry();
        var rejections = new SecurityRejectionAudit(audit, clock, registry);
        rejections.record(RATE_LIMIT, null, "authorization", null, first);
        rejections.record(RATE_LIMIT, null, "authorization", null, second);
        verify(audit).record(ACCESS_DENIED, null, "authorization", null, "Authentication rate limit reached", first);
        verifyNoMoreInteractions(audit);

        rejections.record(RATE_LIMIT, null, "authorization", null, second);
        verify(audit).record(ACCESS_DENIED, null, "authorization", null, "Authentication rate limit reached", second);
        assertThat(registry.get("identity.security.rejections").tag("reason", "rate_limit").counter().count())
                .isEqualTo(3);
        assertThat(registry.get("identity.security.audit.suppressed").tag("reason", "rate_limit").counter().count())
                .isEqualTo(1);
    }
}
