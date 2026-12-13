package com.alergoassist.appointment.infrastructure.adapter.out.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class PostgresOutbox {

    public enum Transport { KAFKA, RABBITMQ }

    public record Event(UUID eventId, String eventType, int eventVersion, UUID aggregateId, String occurredAt,
                        UUID correlationId, JsonNode payload) {}

    public record Claim(Event event, Transport transport, UUID token, int attempts) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    PostgresOutbox(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Claim> claim(int leaseSeconds, int maxAttempts) {
        UUID lease = UUID.randomUUID();
        return jdbc.query("""
                WITH ready AS (
                    SELECT e.id FROM outbox_events e
                    WHERE e.published_at IS NULL AND e.failed_at IS NULL AND e.attempts < ?
                      AND e.available_at <= CURRENT_TIMESTAMP
                      AND (e.lease_until IS NULL OR e.lease_until <= CURRENT_TIMESTAMP)
                      AND NOT EXISTS (
                          SELECT 1 FROM outbox_events earlier
                          WHERE earlier.transport = e.transport AND earlier.appointment_id = e.appointment_id
                            AND earlier.event_sequence < e.event_sequence AND earlier.published_at IS NULL
                      )
                    ORDER BY e.available_at, e.id LIMIT 1 FOR UPDATE OF e SKIP LOCKED
                )
                UPDATE outbox_events e SET lease_token = ?, lease_until = CURRENT_TIMESTAMP + ? * INTERVAL '1 second',
                    attempts = attempts + 1
                FROM ready WHERE e.id = ready.id
                RETURNING e.id, e.event_type, e.schema_version, e.appointment_id, e.occurred_at,
                    e.correlation_id, e.payload, e.transport, e.attempts
                """, (rs, row) -> new Claim(new Event(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getInt("schema_version"), rs.getObject("appointment_id", UUID.class),
                        PostgresAppointments.instant(rs, "occurred_at").toString(), rs.getObject("correlation_id", UUID.class),
                        json.readTree(rs.getString("payload"))), Transport.valueOf(rs.getString("transport")),
                        lease, rs.getInt("attempts")), maxAttempts, lease, leaseSeconds).stream().findFirst();
    }

    public boolean published(Claim claim) {
        return jdbc.update("""
                UPDATE outbox_events SET published_at = CURRENT_TIMESTAMP, lease_token = NULL, lease_until = NULL,
                    last_error = NULL
                WHERE id = ? AND lease_token = ? AND published_at IS NULL AND failed_at IS NULL
                """, claim.event().eventId(), claim.token()) == 1;
    }

    public boolean deliveryFailed(Claim claim, int maxAttempts, int retrySeconds) {
        return jdbc.update("""
                UPDATE outbox_events SET lease_token = NULL, lease_until = NULL, last_error = 'BROKER_UNCONFIRMED',
                    failed_at = CASE WHEN attempts >= ? THEN CURRENT_TIMESTAMP END,
                    available_at = CURRENT_TIMESTAMP + ? * INTERVAL '1 second'
                WHERE id = ? AND lease_token = ? AND published_at IS NULL AND failed_at IS NULL
                """, maxAttempts, retrySeconds, claim.event().eventId(), claim.token()) == 1;
    }

    public int expireExhausted(int maxAttempts) {
        return jdbc.update("""
                UPDATE outbox_events
                SET lease_token = NULL, lease_until = NULL, failed_at = CURRENT_TIMESTAMP, last_error = 'LEASE_EXPIRED'
                WHERE published_at IS NULL AND failed_at IS NULL AND attempts >= ? AND lease_until <= CURRENT_TIMESTAMP
                """, maxAttempts);
    }
}
