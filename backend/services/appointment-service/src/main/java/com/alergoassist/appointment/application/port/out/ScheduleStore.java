package com.alergoassist.appointment.application.port.out;

import com.alergoassist.appointment.domain.Schedule;
import com.alergoassist.appointment.domain.Schedule.ExceptionPeriod;
import com.alergoassist.appointment.domain.Schedule.Period;
import com.alergoassist.appointment.domain.Schedule.Window;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScheduleStore {

    enum Lock { READ, BOOKING, EDIT }

    Optional<Schedule> find(UUID doctorId, Period interval, Lock lock);

    UUID ensureSchedule(UUID doctorId);

    void replaceWindows(UUID scheduleId, List<Window> windows);

    boolean hasFutureOutside(UUID doctorId, Instant now, java.util.function.Predicate<Instant> permits);

    boolean hasOccupied(UUID doctorId, Period period, Instant now);

    ExceptionPeriod saveException(UUID scheduleId, ExceptionPeriod exception, boolean create);

    boolean deleteException(UUID scheduleId, UUID exceptionId);
}
