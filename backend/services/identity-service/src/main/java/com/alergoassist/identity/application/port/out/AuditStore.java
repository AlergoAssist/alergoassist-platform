package com.alergoassist.identity.application.port.out;

import com.alergoassist.identity.domain.model.AuditEvent;

public interface AuditStore {
    void writeAudit(AuditEvent event);
}
