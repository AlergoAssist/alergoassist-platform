package com.alergoassist.appointment.infrastructure.adapter.out.persistence;

import com.alergoassist.appointment.application.port.out.ScheduleStore;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule;
import com.alergoassist.appointment.domain.Schedule.ExceptionPeriod;
import com.alergoassist.appointment.domain.Schedule.ExceptionReason;
import com.alergoassist.appointment.domain.Schedule.Period;
import com.alergoassist.appointment.domain.Schedule.Window;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.NOT_FOUND;
import static com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresAppointments.instant;
import static com.alergoassist.appointment.infrastructure.adapter.out.persistence.PostgresAppointments.utc;

@Repository
class PostgresSchedules implements ScheduleStore {

    private final JdbcTemplate jdbc;

    PostgresSchedules(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Schedule> find(UUID doctorId, Period interval, Lock lock) {
        // Reservations share the row lock. Changes to windows or exceptions take the exclusive lock.
        String clause = switch (lock) {
            case READ -> "";
            case BOOKING -> " FOR SHARE";
            case EDIT -> " FOR UPDATE";
        };
        return jdbc.queryForList("SELECT id FROM doctor_schedules WHERE doctor_id = ?" + clause, UUID.class, doctorId)
                .stream().findFirst().map(id -> load(id, interval));
    }

    private Schedule load(UUID id, Period interval) {
        var windows = jdbc.query("""
                SELECT day_of_week, starts_at, ends_at FROM doctor_schedule_windows WHERE schedule_id = ?
                """, (rs, row) -> new Window(DayOfWeek.of(rs.getInt(1)), rs.getObject(2, LocalTime.class),
                        rs.getObject(3, LocalTime.class)), id);
        List<ExceptionPeriod> exceptions = interval == null ? List.of() : jdbc.query("""
                SELECT id, starts_at, ends_at, reason_code FROM doctor_schedule_exceptions
                WHERE schedule_id = ? AND starts_at < ? AND ends_at > ? ORDER BY starts_at, id
                """, (rs, row) -> new ExceptionPeriod(rs.getObject("id", UUID.class),
                        new Period(instant(rs, "starts_at"), instant(rs, "ends_at")),
                        ExceptionReason.valueOf(rs.getString("reason_code"))),
                id, utc(interval.endAt()), utc(interval.startAt()));
        return new Schedule(id, windows, exceptions);
    }

    @Override
    public UUID ensureSchedule(UUID doctorId) {
        jdbc.update("INSERT INTO doctor_schedules (id, doctor_id) VALUES (?, ?) ON CONFLICT (doctor_id) DO NOTHING",
                UUID.randomUUID(), doctorId);
        return jdbc.queryForObject("SELECT id FROM doctor_schedules WHERE doctor_id = ?", UUID.class, doctorId);
    }

    @Override
    public void replaceWindows(UUID scheduleId, List<Window> windows) {
        jdbc.update("DELETE FROM doctor_schedule_windows WHERE schedule_id = ?", scheduleId);
        if (!windows.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO doctor_schedule_windows (id, schedule_id, day_of_week, starts_at, ends_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, windows, windows.size(), (statement, window) -> {
                        statement.setObject(1, UUID.randomUUID());
                        statement.setObject(2, scheduleId);
                        statement.setInt(3, window.day().getValue());
                        statement.setObject(4, window.startAt());
                        statement.setObject(5, window.endAt());
                    });
        }
    }

    @Override
    public boolean hasFutureOutside(UUID doctorId, Instant now, Predicate<Instant> permits) {
        try (var starts = jdbc.queryForStream("""
                SELECT starts_at FROM appointments WHERE doctor_id = ? AND status <> 'CANCELLED' AND ends_at > ?
                """, (rs, row) -> instant(rs, "starts_at"), doctorId, utc(now))) {
            return starts.anyMatch(permits.negate());
        }
    }

    @Override
    public boolean hasOccupied(UUID doctorId, Period period, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM appointments WHERE doctor_id = ? AND status <> 'CANCELLED' AND ends_at > ?
                      AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                )
                """, Boolean.class, doctorId, utc(now), utc(period.startAt()), utc(period.endAt())));
    }

    @Override
    public ExceptionPeriod saveException(UUID scheduleId, ExceptionPeriod exception, boolean create) {
        var period = exception.period();
        if (create) {
            jdbc.update("""
                    INSERT INTO doctor_schedule_exceptions (id, schedule_id, starts_at, ends_at, reason_code)
                    VALUES (?, ?, ?, ?, ?)
                    """, exception.id(), scheduleId, utc(period.startAt()), utc(period.endAt()), exception.reasonCode().name());
        } else if (jdbc.update("""
                UPDATE doctor_schedule_exceptions SET starts_at = ?, ends_at = ?, reason_code = ?
                WHERE id = ? AND schedule_id = ?
                """, utc(period.startAt()), utc(period.endAt()), exception.reasonCode().name(), exception.id(), scheduleId) != 1) {
            throw new AppointmentFailure(NOT_FOUND, "Schedule exception not found.");
        }
        return exception;
    }

    @Override
    public boolean deleteException(UUID scheduleId, UUID exceptionId) {
        return jdbc.update("DELETE FROM doctor_schedule_exceptions WHERE schedule_id = ? AND id = ?",
                scheduleId, exceptionId) == 1;
    }
}
