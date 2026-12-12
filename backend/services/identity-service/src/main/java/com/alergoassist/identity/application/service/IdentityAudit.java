package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.in.RequestInfo;
import com.alergoassist.identity.application.port.out.AuditStore;
import com.alergoassist.identity.domain.model.AuditEvent;
import com.alergoassist.identity.domain.model.AuditEventType;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdentityAudit {
    private static final Logger LOG = LoggerFactory.getLogger(IdentityAudit.class);
    private final AuditStore store;
    private final Clock clock;

    public IdentityAudit(AuditStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Transactional
    public void record(AuditEventType type, UUID actor, String resource, UUID id, String detail, RequestInfo request) {
        store.writeAudit(new AuditEvent(actor, type, resource, id, detail, request.ipAddress(),
                request.correlationId(), clock.instant()));
        var log = LOG.atInfo().addKeyValue("event_type", type).addKeyValue("resource_type", resource);
        if (MDC.get("correlation_id") == null) {
            log.addKeyValue("correlation_id", request.correlationId());
        }
        log.log("Identity audit event");
    }
}
