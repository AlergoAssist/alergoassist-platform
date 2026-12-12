package com.alergoassist.appointment.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.*;

public record Appointment(UUID id, UUID patientId, UUID doctorId, UUID assignmentId,
                          Instant startAt, Instant endAt, Status status, long version, Instant createdAt,
                          UUID cancelledBy, Instant cancelledAt, CancellationReason reasonCode) {

    public static final Duration DURATION = Duration.ofMinutes(45);

    public enum Status {
        SCHEDULED, CONFIRMED, WAITING, IN_CONSULTATION, COMPLETED, CANCELLED, NO_SHOW;

        Set<Status> next() {
            return switch (this) {
                case SCHEDULED -> Set.of(CONFIRMED, WAITING, CANCELLED);
                case CONFIRMED -> Set.of(WAITING, CANCELLED, NO_SHOW);
                case WAITING -> Set.of(IN_CONSULTATION, CANCELLED);
                case IN_CONSULTATION -> Set.of(COMPLETED);
                case COMPLETED, CANCELLED, NO_SHOW -> Set.of();
            };
        }
    }

    public enum CancellationReason { PATIENT_REQUEST, DOCTOR_UNAVAILABLE, ADMINISTRATIVE, OTHER }

    public Appointment {
        if (!startAt.plus(DURATION).equals(endAt)) {
            throw new AppointmentFailure(INELIGIBLE, "An appointment must last exactly 45 minutes.");
        }
    }

    public static Appointment book(UUID patient, UUID doctor, UUID assignment, Instant start, Instant now) {
        return new Appointment(UUID.randomUUID(), patient, doctor, assignment, start, start.plus(DURATION),
                Status.SCHEDULED, 0, now.truncatedTo(ChronoUnit.MICROS), null, null, null);
    }

    public void requireReschedulable(long expectedVersion, Instant now) {
        requireVersion(expectedVersion);
        if ((status != Status.SCHEDULED && status != Status.CONFIRMED) || !startAt.isAfter(now)) {
            throw new AppointmentFailure(INELIGIBLE, "Only upcoming scheduled or confirmed appointments can be rescheduled.");
        }
    }

    public Appointment reschedule(Instant start) {
        return new Appointment(id, patientId, doctorId, assignmentId, start, start.plus(DURATION), status,
                version + 1, createdAt, cancelledBy, cancelledAt, reasonCode);
    }

    public Appointment transition(Status next, CancellationReason reason, long expectedVersion, UUID actor, Instant now) {
        requireVersion(expectedVersion);
        if ((next == Status.CANCELLED) != (reason != null)) {
            throw new AppointmentFailure(INVALID, "A cancellation requires a reason code and other transitions do not accept it.");
        }
        if (!status.next().contains(next) || (next == Status.NO_SHOW && now.isBefore(endAt))) {
            throw new AppointmentFailure(INELIGIBLE, "The requested status transition is not allowed.");
        }
        boolean cancelled = next == Status.CANCELLED;
        return new Appointment(id, patientId, doctorId, assignmentId, startAt, endAt, next, version + 1, createdAt,
                cancelled ? actor : null, cancelled ? now.truncatedTo(ChronoUnit.MICROS) : null, reason);
    }

    private void requireVersion(long expected) {
        if (version != expected) {
            throw new AppointmentFailure(CONFLICT, "The appointment version is stale.");
        }
    }
}
