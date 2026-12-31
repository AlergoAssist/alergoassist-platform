package com.alergoassist.appointment.application;

import com.alergoassist.appointment.application.port.out.AppointmentStore;
import com.alergoassist.appointment.application.port.out.AppointmentStore.Page;
import com.alergoassist.appointment.application.port.out.AppointmentStore.Query;
import com.alergoassist.appointment.application.port.out.AppointmentStore.Replay;
import com.alergoassist.appointment.application.port.out.Eligibility;
import com.alergoassist.appointment.application.port.out.ScheduleStore;
import com.alergoassist.appointment.application.port.out.ScheduleStore.Lock;
import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Appointment.CancellationReason;
import com.alergoassist.appointment.domain.Appointment.Status;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule;
import com.alergoassist.appointment.domain.Schedule.Period;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.*;

@Service
public class AppointmentService {

    public record Availability(UUID patientId, UUID doctorId, LocalDate date, ZoneId timezone, List<Period> availableSlots) {}

    private final AppointmentStore appointments;
    private final ScheduleStore schedules;
    private final Eligibility eligibility;
    private final Clock clock;
    private final ZoneId zone;
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    AppointmentService(AppointmentStore appointments, ScheduleStore schedules, Eligibility eligibility,
                       Clock clock, ZoneId appointmentZone, PlatformTransactionManager transactions) {
        this.appointments = appointments;
        this.schedules = schedules;
        this.eligibility = eligibility;
        this.clock = clock;
        this.zone = appointmentZone;
        this.write = new TransactionTemplate(transactions);
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
        this.read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public Availability availability(Actor actor, UUID patientId, LocalDate date) {
        actor.doctorScope();
        var assignment = eligibility.currentAssignment(patientId, actor);
        UUID doctorId = assignment.doctorId();
        actor.requireDoctor(doctorId);
        eligibility.requireActiveDoctor(doctorId, actor);
        return calculateAvailability(patientId, doctorId, date, null);
    }

    public Availability availabilityForReschedule(Actor actor, UUID appointmentId, LocalDate date) {
        Appointment appointment = get(actor, appointmentId);
        appointment.requireReschedulable(appointment.version(), clock.instant());
        eligibility.requireActivePatient(appointment.patientId(), actor);
        eligibility.requireActiveDoctor(appointment.doctorId(), actor);
        return calculateAvailability(appointment.patientId(), appointment.doctorId(), date, appointmentId);
    }

    public Eligibility.PatientOptions searchPatients(Actor actor, String search, int page) {
        actor.doctorScope();
        return eligibility.searchPatients(search.strip(), page, actor);
    }

    public Eligibility.PatientName patientName(Actor actor, UUID appointmentId) {
        return eligibility.patientName(get(actor, appointmentId).patientId(), actor);
    }

    public List<AppointmentStore.HistoryItem> history(Actor actor, UUID appointmentId, int page, int size) {
        get(actor, appointmentId);
        return appointments.history(appointmentId, page, size);
    }

    private Availability calculateAvailability(UUID patientId, UUID doctorId, LocalDate date, UUID exceptAppointment) {
        return read.execute(transaction -> {
            Period day = day(date);
            Instant now = clock.instant();
            List<Period> slots = schedules.find(doctorId, day, Lock.READ)
                    .map(schedule -> schedule.slots(date, zone)).orElseGet(List::of);
            List<Period> occupied = appointments.occupied(doctorId, patientId, day, exceptAppointment);
            return new Availability(patientId, doctorId, date, zone, slots.stream()
                    .filter(slot -> slot.startAt().isAfter(now))
                    .filter(slot -> occupied.stream().noneMatch(slot::overlaps))
                    .toList());
        });
    }

    public Appointment reserve(Actor actor, UUID patientId, Instant start, String key) {
        actor.doctorScope();
        String requestHash = requestHash(patientId, start);
        var previous = appointments.replay(actor.id(), key);
        if (previous.isPresent()) {
            return replay(previous.get(), requestHash);
        }
        var assignment = eligibility.currentAssignment(patientId, actor);
        actor.requireDoctor(assignment.doctorId());
        eligibility.requireActiveDoctor(assignment.doctorId(), actor);
        return write.execute(transaction -> {
            if (!appointments.claim(actor.id(), key, requestHash)) {
                return replay(appointments.replay(actor.id(), key).orElseThrow(), requestHash);
            }
            Schedule schedule = lockSchedule(assignment.doctorId(), start);
            Instant now = clock.instant();
            Appointment booked = Appointment.book(patientId, assignment.doctorId(), assignment.assignmentId(), start, now);
            requireSlot(schedule, booked, null, now);
            appointments.insert(booked);
            var doctor = eligibility.doctorName(booked.doctorId(), actor);
            appointments.recordChangeWithDoctorName(null, booked, actor, "CREATED", "AppointmentCreated", now,
                    doctor.firstName() + " " + doctor.lastName());
            appointments.complete(actor.id(), key, booked);
            return booked;
        });
    }

    public Appointment get(Actor actor, UUID id) {
        UUID scope = actor.doctorScope();
        return appointments.find(id).filter(appointment -> scope == null || scope.equals(appointment.doctorId()))
                .orElseThrow(() -> new AppointmentFailure(NOT_FOUND, "Appointment not found."));
    }

    public Page list(Actor actor, Query requested) {
        UUID scope = actor.doctorScope();
        if (scope != null && requested.doctorId() != null) {
            actor.requireDoctor(requested.doctorId());
        }
        return read.execute(transaction -> appointments.list(new Query(requested.patientId(),
                scope == null ? requested.doctorId() : scope, requested.status(),
                requested.from(), requested.to(), requested.page(), requested.size(), requested.sort())));
    }

    public Appointment reschedule(Actor actor, UUID id, Instant start, long version) {
        Appointment observed = get(actor, id);
        observed.requireReschedulable(version, clock.instant());
        eligibility.requireActivePatient(observed.patientId(), actor);
        eligibility.requireActiveDoctor(observed.doctorId(), actor);
        var doctor = eligibility.doctorName(observed.doctorId(), actor);
        return write.execute(transaction -> {
            Schedule schedule = lockSchedule(observed.doctorId(), start);
            Appointment previous = get(actor, id);
            Instant now = clock.instant();
            previous.requireReschedulable(version, now);
            Appointment changed = previous.reschedule(start);
            requireSlot(schedule, changed, id, now);
            appointments.update(changed);
            appointments.recordChangeWithDoctorName(previous, changed, actor, "RESCHEDULED", "AppointmentRescheduled", now,
                    doctor.firstName() + " " + doctor.lastName());
            return changed;
        });
    }

    public Appointment changeStatus(Actor actor, UUID id, Status next, CancellationReason reason, long version) {
        actor.doctorScope();
        return write.execute(transaction -> {
            Appointment previous = get(actor, id);
            Instant now = clock.instant();
            Appointment changed = previous.transition(next, reason, version, actor.id(), now);
            appointments.update(changed);
            appointments.recordChange(previous, changed, actor, next.name(),
                    next == Status.CANCELLED ? "AppointmentCancelled" : "AppointmentStatusChanged", now);
            return changed;
        });
    }

    private Schedule lockSchedule(UUID doctor, Instant start) {
        return schedules.find(doctor, day(start.atZone(zone).toLocalDate()), Lock.BOOKING)
                .orElseThrow(() -> new AppointmentFailure(INELIGIBLE, "The doctor has no schedule."));
    }

    private void requireSlot(Schedule schedule, Appointment appointment, UUID except, Instant now) {
        if (!appointment.startAt().isAfter(now) || !schedule.permits(appointment.startAt(), zone)) {
            throw new AppointmentFailure(INELIGIBLE, "The start must be a future slot in the doctor's schedule.");
        }
        if (appointments.conflicts(appointment.doctorId(), appointment.patientId(),
                new Period(appointment.startAt(), appointment.endAt()), except)) {
            throw new AppointmentFailure(CONFLICT, "The requested slot is already occupied.");
        }
    }

    private Period day(LocalDate date) {
        return new Period(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant());
    }

    private Appointment replay(Replay replay, String requestHash) {
        if (!replay.requestHash().equals(requestHash) || replay.response() == null) {
            throw new AppointmentFailure(CONFLICT, "The idempotency key already belongs to a different request.");
        }
        return replay.response();
    }

    private String requestHash(UUID patient, Instant start) {
        try {
            byte[] value = (patient + "\n" + start).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }
}
