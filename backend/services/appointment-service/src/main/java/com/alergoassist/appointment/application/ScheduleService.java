package com.alergoassist.appointment.application;

import com.alergoassist.appointment.application.port.out.Eligibility;
import com.alergoassist.appointment.application.port.out.ScheduleStore;
import com.alergoassist.appointment.application.port.out.ScheduleStore.Lock;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule;
import com.alergoassist.appointment.domain.Schedule.ExceptionPeriod;
import com.alergoassist.appointment.domain.Schedule.ExceptionReason;
import com.alergoassist.appointment.domain.Schedule.Period;
import com.alergoassist.appointment.domain.Schedule.Window;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.*;

@Service
public class ScheduleService {

    private final ScheduleStore store;
    private final Eligibility eligibility;
    private final Clock clock;
    private final ZoneId zone;
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    ScheduleService(ScheduleStore store, Eligibility eligibility, Clock clock,
                    ZoneId appointmentZone, PlatformTransactionManager transactions) {
        this.store = store;
        this.eligibility = eligibility;
        this.clock = clock;
        this.zone = appointmentZone;
        this.write = new TransactionTemplate(transactions);
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
        this.read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public Schedule get(Actor actor, UUID doctor, LocalDate from, LocalDate through) {
        actor.requireDoctor(doctor);
        LocalDate start = from == null ? LocalDate.now(clock.withZone(zone)) : from;
        LocalDate last = through == null ? start.plusDays(30) : through;
        if (last.isBefore(start) || last.isAfter(start.plusDays(365))) {
            throw new AppointmentFailure(INVALID, "The exception range must span at most 366 days.");
        }
        return read.execute(transaction -> load(doctor,
                new Period(start.atStartOfDay(zone).toInstant(), last.plusDays(1).atStartOfDay(zone).toInstant()), Lock.READ));
    }

    public List<Window> replace(Actor actor, UUID doctor, List<Window> windows) {
        actor.requireAdmin();
        eligibility.requireActiveDoctor(doctor, actor);
        Schedule proposed = new Schedule(null, windows, List.of());
        return write.execute(transaction -> {
            UUID scheduleId = store.ensureSchedule(doctor);
            load(doctor, null, Lock.EDIT);
            Instant now = clock.instant();
            if (store.hasFutureOutside(doctor, now, start -> proposed.permits(start, zone))) {
                throw new AppointmentFailure(CONFLICT, "Existing appointments must be resolved before changing this schedule.");
            }
            store.replaceWindows(scheduleId, proposed.windows());
            return proposed.windows();
        });
    }

    public ExceptionPeriod saveException(Actor actor, UUID doctor, UUID exceptionId, LocalDate date,
                                         LocalTime startTime, LocalTime endTime, ExceptionReason reason) {
        actor.requireAdmin();
        if ((startTime == null) != (endTime == null)
                || (startTime != null && !startTime.isBefore(endTime))) {
            throw new AppointmentFailure(INVALID, "Supply a complete time interval or omit both times for a full day.");
        }
        if (startTime != null) {
            Schedule.requireDatabasePrecision(startTime, endTime);
        }
        Instant start = startTime == null ? date.atStartOfDay(zone).toInstant() : Schedule.boundary(date, startTime, zone);
        Instant end = endTime == null ? date.plusDays(1).atStartOfDay(zone).toInstant() : Schedule.boundary(date, endTime, zone);
        Period period = new Period(start, end);
        boolean create = exceptionId == null;
        var exception = new ExceptionPeriod(create ? UUID.randomUUID() : exceptionId, period, reason);
        return write.execute(transaction -> {
            Schedule schedule = load(doctor, null, Lock.EDIT);
            if (store.hasOccupied(doctor, period, clock.instant())) {
                throw new AppointmentFailure(CONFLICT, "Existing appointments must be resolved before blocking this time.");
            }
            return store.saveException(schedule.id(), exception, create);
        });
    }

    public void deleteException(Actor actor, UUID doctor, UUID exceptionId) {
        actor.requireAdmin();
        write.executeWithoutResult(transaction -> {
            Schedule schedule = load(doctor, null, Lock.EDIT);
            if (!store.deleteException(schedule.id(), exceptionId)) {
                throw new AppointmentFailure(NOT_FOUND, "Schedule exception not found.");
            }
        });
    }

    private Schedule load(UUID doctor, Period interval, Lock lock) {
        return store.find(doctor, interval, lock)
                .orElseThrow(() -> new AppointmentFailure(NOT_FOUND, "Doctor schedule not found."));
    }
}
