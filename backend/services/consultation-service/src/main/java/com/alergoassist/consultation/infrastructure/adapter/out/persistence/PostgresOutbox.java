package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.application.port.out.OutboxStore;
import com.alergoassist.consultation.domain.Consultation;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
class PostgresOutbox implements OutboxStore {
    private final JdbcTemplate jdbc; private final ObjectMapper json;
    PostgresOutbox(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    public void appendCompleted(Consultation c, UUID correlationId, Instant occurredAt) {
        var payload = new LinkedHashMap<String,Object>(); payload.put("consultationId",c.id()); payload.put("appointmentId",c.appointmentId()); payload.put("patientId",c.patientId()); payload.put("doctorId",c.doctorId()); payload.put("reason",c.reason()); payload.put("symptoms",c.symptoms()); payload.put("observations",c.observations()); payload.put("diagnosis",c.diagnosis()); payload.put("treatment",c.treatment()); payload.put("recommendations",c.recommendations()); payload.put("completedAt",c.completedAt()); payload.put("version",c.version());
        var event = new LinkedHashMap<String,Object>(); event.put("eventId", UUID.randomUUID()); event.put("eventType", "ConsultationCompleted"); event.put("eventVersion", 1); event.put("aggregateId", c.id()); event.put("occurredAt", occurredAt); event.put("correlationId", correlationId); event.put("payload", payload);
        jdbc.update("INSERT INTO consultation_outbox (id, consultation_id, event_type, event_version, payload, correlation_id, occurred_at, available_at) VALUES (?, ?, 'ConsultationCompleted', 1, CAST(? AS jsonb), ?, ?, ?)", event.get("eventId"), c.id(), json.writeValueAsString(event), correlationId, Timestamp.from(occurredAt), Timestamp.from(occurredAt));
    }
}
