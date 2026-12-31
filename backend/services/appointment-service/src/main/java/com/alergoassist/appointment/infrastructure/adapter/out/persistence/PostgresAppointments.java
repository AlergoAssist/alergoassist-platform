package com.alergoassist.appointment.infrastructure.adapter.out.persistence;

import com.alergoassist.appointment.application.Actor;
import com.alergoassist.appointment.application.port.out.AppointmentStore;
import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Appointment.CancellationReason;
import com.alergoassist.appointment.domain.Appointment.Status;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule.Period;
import jakarta.persistence.EntityManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.CONFLICT;

@Repository
class PostgresAppointments implements AppointmentStore {

    private static final String OVERLAP = """
            FROM appointments
            WHERE status <> 'CANCELLED' AND (doctor_id = ? OR patient_id = ?)
              AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
            """;
    private static final String PROJECTION = """
            SELECT id, patient_id, doctor_id, assignment_id, starts_at, ends_at, status,
                   version, created_at, cancelled_by, cancelled_at, cancellation_reason
            """;
    private final EntityManager entities;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    PostgresAppointments(EntityManager entities, JdbcTemplate jdbc, ObjectMapper json) {
        this.entities = entities;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Appointment> find(UUID id) {
        return Optional.ofNullable(entities.find(AppointmentRow.class, id)).map(AppointmentRow::toDomain);
    }

    @Override
    public Page list(Query query) {
        var filter = new StringBuilder(" FROM appointments WHERE true");
        var args = new ArrayList<>();
        addFilter(filter, args, "patient_id = ?", query.patientId());
        addFilter(filter, args, "doctor_id = ?", query.doctorId());
        addFilter(filter, args, "status = ?", query.status() == null ? null : query.status().name());
        addFilter(filter, args, "starts_at >= ?", utc(query.from()));
        addFilter(filter, args, "starts_at < ?", utc(query.to()));
        long count = jdbc.queryForObject("SELECT count(*)" + filter, Long.class, args.toArray());
        int offset = query.page() * query.size();
        if (offset >= count) {
            return new Page(List.of(), query.page(), query.size(), count, Math.ceilDiv(count, query.size()));
        }
        String order = query.sort() == Sort.START_DESC ? " DESC" : " ASC";
        args.add(query.size());
        args.add(offset);
        var content = jdbc.query(PROJECTION + filter + " ORDER BY starts_at" + order + ", id ASC LIMIT ? OFFSET ?",
                this::map, args.toArray());
        return new Page(content, query.page(), query.size(), count, Math.ceilDiv(count, query.size()));
    }

    @Override
    public List<Period> occupied(UUID doctorId, UUID patientId, Period day, UUID exceptAppointment) {
        return jdbc.query("SELECT id, starts_at, ends_at " + OVERLAP,
                (rs, row) -> Map.entry(rs.getObject("id", UUID.class), new Period(instant(rs, "starts_at"), instant(rs, "ends_at"))),
                doctorId, patientId, utc(day.startAt()), utc(day.endAt())).stream()
                .filter(row -> !row.getKey().equals(exceptAppointment)).map(Map.Entry::getValue).toList();
    }

    @Override
    public List<HistoryItem> history(UUID appointmentId, int page, int size) {
        return jdbc.query("""
                SELECT id, event_type, actor_id, occurred_at, previous_value::text, new_value::text
                FROM appointment_audit_events WHERE appointment_id = ?
                ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?
                """, (rs, row) -> new HistoryItem(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getObject("actor_id", UUID.class), instant(rs, "occurred_at"),
                        historyValue(rs.getString(5)), historyValue(rs.getString(6))), appointmentId, size, page * size);
    }

    private HistoryValue historyValue(String value) {
        return value == null ? null : json.readValue(value, HistoryValue.class);
    }

    @Override
    public boolean conflicts(UUID doctorId, UUID patientId, Period period, UUID exceptAppointment) {
        var args = new ArrayList<>(List.of(doctorId, patientId, utc(period.startAt()), utc(period.endAt())));
        String exclude = "";
        if (exceptAppointment != null) {
            exclude = " AND id <> ?";
            args.add(exceptAppointment);
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 " + OVERLAP + exclude + ")",
                Boolean.class, args.toArray()));
    }

    @Override
    public void insert(Appointment appointment) {
        entities.persist(new AppointmentRow(appointment));
        entities.flush();
    }

    @Override
    public void update(Appointment appointment) {
        // A single compare-and-set applies even when the new start instant is unchanged.
        int changed = jdbc.update("""
                UPDATE appointments SET starts_at = ?, ends_at = ?, status = ?, version = ?,
                    cancelled_by = ?, cancelled_at = ?, cancellation_reason = ?
                WHERE id = ? AND version = ?
                """, utc(appointment.startAt()), utc(appointment.endAt()), appointment.status().name(),
                appointment.version(), appointment.cancelledBy(), utc(appointment.cancelledAt()),
                appointment.reasonCode() == null ? null : appointment.reasonCode().name(),
                appointment.id(), appointment.version() - 1);
        if (changed != 1) {
            throw new AppointmentFailure(CONFLICT, "The appointment version is stale.");
        }
    }

    @Override
    public Optional<Replay> replay(UUID actorId, String key) {
        return jdbc.query("""
                SELECT request_hash, response::text FROM idempotency_records WHERE actor_id = ? AND idempotency_key = ?
                """, (rs, row) -> {
                    String response = rs.getString(2);
                    return new Replay(rs.getString(1), response == null ? null : json.readValue(response, Appointment.class));
                }, actorId, key).stream().findFirst();
    }

    @Override
    public boolean claim(UUID actorId, String key, String requestHash) {
        return jdbc.update("""
                INSERT INTO idempotency_records (actor_id, idempotency_key, request_hash) VALUES (?, ?, ?)
                ON CONFLICT (actor_id, idempotency_key) DO NOTHING
                """, actorId, key, requestHash) == 1;
    }

    @Override
    public void complete(UUID actorId, String key, Appointment response) {
        jdbc.update("""
                UPDATE idempotency_records SET appointment_id = ?, response = CAST(? AS jsonb)
                WHERE actor_id = ? AND idempotency_key = ?
                """, response.id(), json.writeValueAsString(response), actorId, key);
    }

    @Override
    public void recordChange(Appointment previous, Appointment current, Actor actor, String auditEvent, String outboxEvent,
                             Instant occurredAt) {
        recordChangeWithDoctorName(previous, current, actor, auditEvent, outboxEvent, occurredAt, null);
    }

    @Override
    public void recordChangeWithDoctorName(Appointment previous, Appointment current, Actor actor, String auditEvent,
                                           String outboxEvent, Instant occurredAt, String doctorDisplayName) {
        var value = snapshot(current);
        jdbc.update("""
                INSERT INTO appointment_audit_events
                    (id, appointment_id, actor_id, event_type, correlation_id, occurred_at, previous_value, new_value)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))
                """, UUID.randomUUID(), current.id(), actor.id(), auditEvent, actor.correlationId(), utc(occurredAt),
                previous == null ? null : json.writeValueAsString(snapshot(previous)), json.writeValueAsString(value));
        var payload = new LinkedHashMap<>(value);
        payload.put("patientId", current.patientId());
        payload.put("doctorId", current.doctorId());
        payload.put("assignmentId", current.assignmentId());
        if (doctorDisplayName != null && !doctorDisplayName.isBlank()) payload.put("doctorDisplayName", doctorDisplayName);
        if ("AppointmentCancelled".equals(outboxEvent)) payload.put("cancellationNotice", true);
        appendEvent(current, actor, occurredAt, "KAFKA", outboxEvent, payload);
        if (!outboxEvent.equals("AppointmentStatusChanged")) {
            appendEvent(current, actor, occurredAt, "RABBITMQ", "AppointmentReminderRequested", Map.of(
                    "patientId", current.patientId(), "doctorId", current.doctorId(), "startAt", current.startAt(),
                    "appointmentVersion", current.version(),
                    "action", current.status() == Status.CANCELLED ? "CANCEL" : "UPSERT"));
        }
    }

    private void appendEvent(Appointment appointment, Actor actor, Instant occurredAt, String transport,
                             String eventType, Map<String, Object> payload) {
        jdbc.update("""
                INSERT INTO outbox_events (id, appointment_id, event_type, schema_version, payload, occurred_at,
                    transport, event_sequence, correlation_id)
                VALUES (?, ?, ?, 1, CAST(? AS jsonb), ?, ?, ?, ?)
                """, UUID.randomUUID(), appointment.id(), eventType, json.writeValueAsString(payload), utc(occurredAt),
                transport, appointment.version(), actor.correlationId());
    }

    private Map<String, Object> snapshot(Appointment appointment) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("status", appointment.status());
        fields.put("startAt", appointment.startAt());
        fields.put("endAt", appointment.endAt());
        fields.put("version", appointment.version());
        if (appointment.reasonCode() != null) {
            fields.put("reasonCode", appointment.reasonCode());
        }
        return fields;
    }

    private Appointment map(ResultSet rs, int row) throws SQLException {
        String reason = rs.getString("cancellation_reason");
        return new Appointment(rs.getObject("id", UUID.class), rs.getObject("patient_id", UUID.class),
                rs.getObject("doctor_id", UUID.class), rs.getObject("assignment_id", UUID.class),
                instant(rs, "starts_at"), instant(rs, "ends_at"), Status.valueOf(rs.getString("status")),
                rs.getLong("version"), instant(rs, "created_at"), rs.getObject("cancelled_by", UUID.class),
                instant(rs, "cancelled_at"), reason == null ? null : CancellationReason.valueOf(reason));
    }

    private void addFilter(StringBuilder sql, List<Object> args, String clause, Object value) {
        if (value != null) {
            sql.append(" AND ").append(clause);
            args.add(value);
        }
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getObject(column, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }

    static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
