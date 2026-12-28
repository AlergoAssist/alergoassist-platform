package com.alergoassist.appointment.infrastructure.adapter.in.rest;

import com.alergoassist.appointment.application.AppointmentService;
import com.alergoassist.appointment.application.port.out.AppointmentStore.Query;
import com.alergoassist.appointment.application.port.out.AppointmentStore.HistoryItem;
import com.alergoassist.appointment.application.port.out.AppointmentStore.Sort;
import com.alergoassist.appointment.application.port.out.Eligibility.PatientName;
import com.alergoassist.appointment.application.port.out.Eligibility.PatientOptions;
import com.alergoassist.appointment.domain.Appointment;
import com.alergoassist.appointment.domain.Appointment.CancellationReason;
import com.alergoassist.appointment.domain.Appointment.Status;
import com.alergoassist.appointment.domain.AppointmentFailure;
import com.alergoassist.appointment.domain.Schedule.Period;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import static com.alergoassist.appointment.domain.AppointmentFailure.Kind.INVALID;

@RestController
@RequestMapping(AppointmentController.PATH)
class AppointmentController {

    static final String PATH = "/api/v1/appointments";

    record Reservation(@NotNull UUID patientId, @NotNull OffsetDateTime startAt) {}
    record ChangeTime(@NotNull OffsetDateTime startAt, @NotNull @Min(0) Long version) {}
    record ChangeStatus(@NotNull Status status, CancellationReason reasonCode, @NotNull @Min(0) Long version) {}
    record Slot(OffsetDateTime startAt, OffsetDateTime endAt) {}
    record Availability(UUID patientId, UUID doctorId, LocalDate date, String timezone, List<Slot> availableSlots) {}
    record View(UUID id, UUID patientId, UUID doctorId, UUID assignmentId, OffsetDateTime startAt, OffsetDateTime endAt,
                Status status, long version, Instant createdAt, UUID cancelledBy, Instant cancelledAt,
                CancellationReason reasonCode) {}
    record Page(List<View> content, int page, int size, long totalElements, long totalPages) {}

    private final AppointmentService appointments;
    private final ZoneId zone;

    AppointmentController(AppointmentService appointments, ZoneId appointmentZone) {
        this.appointments = appointments;
        this.zone = appointmentZone;
    }

    @PostMapping
    @Operation(summary = "Reserve an appointment using the current patient assignment")
    ResponseEntity<View> reserve(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                 @RequestHeader("Idempotency-Key") @Pattern(regexp = "[!-~]{1,128}") String key,
                                 @Valid @RequestBody Reservation body) {
        var booked = appointments.reserve(AppointmentRequest.actor(jwt, request), body.patientId(),
                body.startAt().toInstant(), key);
        return ResponseEntity.created(URI.create(PATH + "/" + booked.id())).body(view(booked));
    }

    @GetMapping("/availability")
    @Operation(summary = "Calculate available slots for a patient's current doctor")
    Availability availability(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @RequestParam UUID patientId,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        var result = appointments.availability(AppointmentRequest.actor(jwt, request), patientId, date);
        return availabilityView(result);
    }

    @GetMapping("/{id}/availability")
    @Operation(summary = "Calculate available slots for rescheduling with the original doctor")
    Availability rescheduleAvailability(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                        HttpServletRequest request,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return availabilityView(appointments.availabilityForReschedule(AppointmentRequest.actor(jwt, request), id, date));
    }

    @GetMapping("/patients")
    @Operation(summary = "Find eligible patients in the caller's appointment scope")
    PatientOptions patients(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                            @RequestParam(defaultValue = "") @Size(max = 100) String search,
                            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page) {
        return appointments.searchPatients(AppointmentRequest.actor(jwt, request), search, page);
    }

    @GetMapping("/{id}/patient")
    @Operation(summary = "Get the display name of the patient of a scoped appointment")
    PatientName patient(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return appointments.patientName(AppointmentRequest.actor(jwt, request), id);
    }

    @GetMapping("/{id}/history")
    @Operation(summary = "Get the audit history of a scoped appointment")
    List<HistoryItem> history(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                              @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
                              @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return appointments.history(AppointmentRequest.actor(jwt, request), id, page, size);
    }

    private Availability availabilityView(AppointmentService.Availability result) {
        return new Availability(result.patientId(), result.doctorId(), result.date(), result.timezone().getId(),
                result.availableSlots().stream().map(this::slot).toList());
    }

    @GetMapping
    @Operation(summary = "List appointments in the caller's scope")
    Page list(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
              @RequestParam(required = false) UUID patientId, @RequestParam(required = false) UUID doctorId,
              @RequestParam(required = false) Status status,
              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
              @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
              @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
              @RequestParam(defaultValue = "startAt,asc") String sort) {
        if (dateFrom != null && dateTo != null && dateTo.isBefore(dateFrom)) {
            throw new AppointmentFailure(INVALID, "The end date must not precede the start date.");
        }
        Sort order = switch (sort) {
            case "startAt,asc" -> Sort.START_ASC;
            case "startAt,desc" -> Sort.START_DESC;
            default -> throw new AppointmentFailure(INVALID, "Sort must be startAt,asc or startAt,desc.");
        };
        var query = new Query(patientId, doctorId, status,
                dateFrom == null ? null : dateFrom.atStartOfDay(zone).toInstant(),
                dateTo == null ? null : dateTo.plusDays(1).atStartOfDay(zone).toInstant(), page, size, order);
        var result = appointments.list(AppointmentRequest.actor(jwt, request), query);
        return new Page(result.content().stream().map(this::view).toList(), result.page(), result.size(),
                result.totalElements(), result.totalPages());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an appointment in the caller's scope")
    View get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return view(appointments.get(AppointmentRequest.actor(jwt, request), id));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Reschedule an upcoming appointment with its original doctor")
    View reschedule(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                    @Valid @RequestBody ChangeTime body) {
        return view(appointments.reschedule(AppointmentRequest.actor(jwt, request), id,
                body.startAt().toInstant(), body.version()));
    }

    @PatchMapping("/{id}/status")
    @Operation(summary = "Advance or cancel an appointment")
    View status(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                @Valid @RequestBody ChangeStatus body) {
        return view(appointments.changeStatus(AppointmentRequest.actor(jwt, request), id,
                body.status(), body.reasonCode(), body.version()));
    }

    private View view(Appointment value) {
        return new View(value.id(), value.patientId(), value.doctorId(), value.assignmentId(),
                value.startAt().atZone(zone).toOffsetDateTime(), value.endAt().atZone(zone).toOffsetDateTime(),
                value.status(), value.version(), value.createdAt(), value.cancelledBy(), value.cancelledAt(), value.reasonCode());
    }

    private Slot slot(Period period) {
        return new Slot(period.startAt().atZone(zone).toOffsetDateTime(), period.endAt().atZone(zone).toOffsetDateTime());
    }
}
