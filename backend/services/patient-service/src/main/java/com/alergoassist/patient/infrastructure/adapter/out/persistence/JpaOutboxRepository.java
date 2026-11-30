package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.port.out.OutboxPort;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JpaOutboxRepository implements OutboxPort {

    record Claim(UUID id, UUID owner, String payload, String correlationId, int attempts) {
    }

    private static final String PENDING = """
            status = 'PENDING' and event_type = 'PatientAssigned' and event_version = 1
            """;

    private final EntityManager entities;
    private final JdbcClient jdbc;

    JpaOutboxRepository(EntityManager entities, JdbcClient jdbc) {
        this.entities = entities;
        this.jdbc = jdbc;
    }

    @Override
    public void append(PatientAssigned event) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("patientId", event.patientId());
        data.put("assignmentId", event.assignmentId());
        data.put("doctorId", event.doctorId());
        data.put("previousDoctorId", event.previousDoctorId());
        data.put("assignedBy", event.assignedBy());
        data.put("assignmentType", event.previousDoctorId() == null ? "INITIAL" : "REASSIGNMENT");

        var payload = Map.<String, Object>of("eventId", event.eventId(), "eventType", "PatientAssigned",
                "eventVersion", 1, "source", "patient-service", "occurredAt", event.occurredAt().toString(),
                "correlationId", event.correlationId(), "data", data);
        entities.persist(new OutboxEventEntity(event, payload));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Claim> claim(int maxAttempts) {
        UUID owner = UUID.randomUUID();
        // Use the database clock for leases so different instance clocks cannot steal valid claims.
        return jdbc.sql("""
                with due as (
                    select id from outbox_events where
                """ + PENDING + """
                      and attempts < :maxAttempts and next_attempt_at <= statement_timestamp()
                      and (locked_until is null or locked_until <= statement_timestamp())
                    order by next_attempt_at, created_at, id limit 1 for update skip locked
                )
                update outbox_events e set locked_by = :owner, locked_until = statement_timestamp() + interval '30 seconds',
                    attempts = attempts + 1
                from due where due.id = e.id
                returning e.id, e.payload::text as payload, e.payload ->> 'correlationId' as correlation_id, e.attempts
                """).param("owner", owner.toString()).param("maxAttempts", maxAttempts).query((row, index) ->
                new Claim(row.getObject("id", UUID.class), owner, row.getString("payload"),
                        row.getString("correlation_id"), row.getInt("attempts"))).optional();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int failExhausted(int maxAttempts) {
        return jdbc.sql("""
                with exhausted as (
                    select id from outbox_events where
                """ + PENDING + """
                      and attempts >= :maxAttempts and (locked_until is null or locked_until <= statement_timestamp())
                    order by next_attempt_at, created_at, id limit 25 for update skip locked
                )
                update outbox_events e set status = 'FAILED', locked_by = null, locked_until = null,
                    last_error = 'ATTEMPTS_EXHAUSTED' from exhausted where exhausted.id = e.id
                """).param("maxAttempts", maxAttempts).update();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean complete(Claim claim, OutboxStatus status, String error, int retrySeconds) {
        return jdbc.sql("""
                update outbox_events set status = :status, locked_by = null, locked_until = null, last_error = :error,
                    published_at = case when :status = 'PUBLISHED' then greatest(statement_timestamp(), created_at) end,
                    next_attempt_at = case when :status = 'PENDING'
                        then greatest(statement_timestamp() + :retrySeconds * interval '1 second', created_at)
                        else next_attempt_at end
                where id = :id and status = 'PENDING' and locked_by = :owner and locked_until > clock_timestamp()
                """).param("id", claim.id()).param("owner", claim.owner().toString()).param("status", status.name())
                .param("error", error, java.sql.Types.VARCHAR).param("retrySeconds", retrySeconds).update() == 1;
    }

    int pending() {
        return jdbc.sql("select count(*) from (select 1 from outbox_events where " + PENDING + " limit 10001) pending")
                .query(Integer.class).single();
    }
}
