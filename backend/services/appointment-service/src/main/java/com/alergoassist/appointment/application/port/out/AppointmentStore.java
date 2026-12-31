package com.alergoassist.appointment.application.port.out;

import com.alergoassist.appointment.application.Actor;
import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Schedule.Period;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppointmentStore {

    enum Sort { START_ASC, START_DESC }

    record Query(UUID patientId, UUID doctorId, Appointment.Status status, Instant from, Instant to,
                 int page, int size, Sort sort) {}

    record Page(List<Appointment> content, int page, int size, long totalElements, long totalPages) {}

    record Replay(String requestHash, Appointment response) {}

    record HistoryValue(Appointment.Status status, Instant startAt, Instant endAt, long version,
                        Appointment.CancellationReason reasonCode) {}

    record HistoryItem(UUID id, String eventType, UUID performedBy, Instant occurredAt,
                       HistoryValue previousValue, HistoryValue newValue) {}

    Optional<Appointment> find(UUID id);

    Page list(Query query);

    List<Period> occupied(UUID doctorId, UUID patientId, Period day, UUID exceptAppointment);

    List<HistoryItem> history(UUID appointmentId, int page, int size);

    boolean conflicts(UUID doctorId, UUID patientId, Period period, UUID exceptAppointment);

    void insert(Appointment appointment);

    void update(Appointment appointment);

    Optional<Replay> replay(UUID actorId, String key);

    boolean claim(UUID actorId, String key, String requestHash);

    void complete(UUID actorId, String key, Appointment response);

    void recordChange(Appointment previous, Appointment current, Actor actor, String auditEvent, String outboxEvent,
                      Instant occurredAt);

    default void recordChangeWithDoctorName(Appointment previous, Appointment current, Actor actor, String auditEvent,
                                            String outboxEvent, Instant occurredAt, String doctorDisplayName) {
        recordChange(previous, current, actor, auditEvent, outboxEvent, occurredAt);
    }
}
