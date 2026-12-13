package com.alergoassist.appointment.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.INELIGIBLE;

public record Schedule(UUID id, List<Window> windows, List<ExceptionPeriod> exceptions) {

    public enum ExceptionReason { ABSENCE, VACATION, LEAVE, TIME_BLOCK, NON_WORKING_DAY }

    public record Period(Instant startAt, Instant endAt) {
        public Period {
            if (!startAt.isBefore(endAt)) {
                throw new AppointmentFailure(INELIGIBLE, "The end must follow the start.");
            }
        }

        public boolean overlaps(Period other) {
            return startAt.isBefore(other.endAt) && other.startAt.isBefore(endAt);
        }
    }

    public record Window(DayOfWeek day, LocalTime startAt, LocalTime endAt) {
        public Window {
            requireDatabasePrecision(startAt, endAt);
            if (Duration.between(startAt, endAt).compareTo(Appointment.DURATION) < 0) {
                throw new AppointmentFailure(INELIGIBLE, "A schedule window must fit a 45-minute appointment.");
            }
        }
    }

    public record ExceptionPeriod(UUID id, Period period, ExceptionReason reasonCode) {}

    public Schedule {
        windows = windows.stream().sorted(Comparator.comparing(Window::day).thenComparing(Window::startAt)).toList();
        exceptions = List.copyOf(exceptions);
        for (int i = 1; i < windows.size(); i++) {
            Window previous = windows.get(i - 1);
            Window current = windows.get(i);
            if (current.day() == previous.day() && current.startAt().isBefore(previous.endAt())) {
                throw new AppointmentFailure(INELIGIBLE, "Weekly schedule windows must not overlap.");
            }
        }
    }

    public boolean permits(Instant start, ZoneId zone) {
        return slots(start.atZone(zone).toLocalDate(), zone).stream().anyMatch(slot -> slot.startAt().equals(start));
    }

    public List<Period> slots(LocalDate date, ZoneId zone) {
        List<Period> result = new ArrayList<>();
        for (Window window : windows) {
            if (window.day() != date.getDayOfWeek()) {
                continue;
            }
            Instant start = boundary(date, window.startAt(), zone);
            Instant limit = boundary(date, window.endAt(), zone);
            for (Instant end = start.plus(Appointment.DURATION); !end.isAfter(limit);
                    start = end, end = end.plus(Appointment.DURATION)) {
                Period slot = new Period(start, end);
                if (exceptions.stream().noneMatch(exception -> slot.overlaps(exception.period()))) {
                    result.add(slot);
                }
            }
        }
        return List.copyOf(result);
    }

    public static Instant boundary(LocalDate date, LocalTime time, ZoneId zone) {
        LocalDateTime local = date.atTime(time);
        var transition = zone.getRules().getTransition(local);
        // Missing wall times meet at the transition instead of extending a window into the next one.
        return transition != null && transition.isGap() ? transition.getInstant() : local.atZone(zone).toInstant();
    }

    public static void requireDatabasePrecision(LocalTime start, LocalTime end) {
        if (start.getNano() % 1000 != 0 || end.getNano() % 1000 != 0) {
            throw new AppointmentFailure(INELIGIBLE, "Schedule times must use at most microsecond precision.");
        }
    }
}
