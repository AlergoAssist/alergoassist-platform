package com.alergoassist.appointment;

import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Appointment.Status;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule;
import com.alergoassist.appointment.domain.Schedule.ExceptionPeriod;
import com.alergoassist.appointment.domain.Schedule.ExceptionReason;
import com.alergoassist.appointment.domain.Schedule.Period;
import com.alergoassist.appointment.domain.Schedule.Window;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppointmentRulesTests {

    private static final UUID ACTOR = UUID.randomUUID();
    private static final Instant START = Instant.parse("2035-01-01T13:00:00Z");
    private static final Instant BEFORE = START.minusSeconds(1);

    @Test
    void enforcesTransitionsAndNoShowTime() {
        var scheduled = Appointment.book(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), START, BEFORE);
        assertThatThrownBy(() -> scheduled.transition(Status.COMPLETED, null, 0, ACTOR, BEFORE))
                .isInstanceOf(AppointmentFailure.class);
        var confirmed = scheduled.transition(Status.CONFIRMED, null, 0, ACTOR, BEFORE);
        assertThatThrownBy(() -> confirmed.transition(Status.NO_SHOW, null, 1, ACTOR, START))
                .isInstanceOf(AppointmentFailure.class);
        assertThat(confirmed.transition(Status.NO_SHOW, null, 1, ACTOR, confirmed.endAt()).status())
                .isEqualTo(Status.NO_SHOW);
        var waiting = confirmed.transition(Status.WAITING, null, 1, ACTOR, START);
        var consulting = waiting.transition(Status.IN_CONSULTATION, null, 2, ACTOR, START);
        var completed = consulting.transition(Status.COMPLETED, null, 3, ACTOR, START);
        assertThatThrownBy(() -> completed.transition(Status.CANCELLED, Appointment.CancellationReason.OTHER, 4, ACTOR, START))
                .isInstanceOf(AppointmentFailure.class);
        assertThatThrownBy(() -> scheduled.requireReschedulable(0, START)).isInstanceOf(AppointmentFailure.class);
    }

    @Test
    void rejectsShortAndOverlappingWindowsAndUsesHalfOpenSlots() {
        var monday = DayOfWeek.MONDAY;
        var eight = LocalTime.of(8, 0);
        assertThatThrownBy(() -> new Window(monday, eight, LocalTime.of(8, 44))).isInstanceOf(AppointmentFailure.class);
        var morning = new Window(monday, eight, LocalTime.of(10, 0));
        var overlap = new Window(monday, LocalTime.of(9, 0), LocalTime.of(11, 0));
        assertThatThrownBy(() -> new Schedule(UUID.randomUUID(), List.of(morning, overlap), List.of()))
                .isInstanceOf(AppointmentFailure.class);
        var exception = new ExceptionPeriod(UUID.randomUUID(),
                new Period(START.plusSeconds(2700), START.plusSeconds(3600)), ExceptionReason.TIME_BLOCK);
        var schedule = new Schedule(UUID.randomUUID(), List.of(morning), List.of(exception));
        assertThat(schedule.slots(LocalDate.of(2035, 1, 1), ZoneId.of("America/Guayaquil")))
                .containsExactly(new Period(START, START.plusSeconds(2700)));
    }

    @Test
    void domainRejectsAppointmentWithAlteredDuration() {
        assertThatThrownBy(() -> new Appointment(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                START, START.plusSeconds(3600), Status.SCHEDULED, 0, BEFORE, null, null, null))
                .isInstanceOf(AppointmentFailure.class);
    }

    @Test
    void keepsWindowBoundariesOrderedWhenAConfiguredZoneSkipsWallTime() {
        var date = LocalDate.of(2035, 3, 11);
        var zone = ZoneId.of("America/New_York");
        var first = new Window(date.getDayOfWeek(), LocalTime.of(1, 15), LocalTime.of(2, 45));
        var second = new Window(date.getDayOfWeek(), LocalTime.of(3, 0), LocalTime.of(4, 0));
        var slots = new Schedule(UUID.randomUUID(), List.of(first, second), List.of()).slots(date, zone);
        assertThat(slots).hasSize(2);
        assertThat(slots.get(0).endAt()).isEqualTo(slots.get(1).startAt());
    }
}
