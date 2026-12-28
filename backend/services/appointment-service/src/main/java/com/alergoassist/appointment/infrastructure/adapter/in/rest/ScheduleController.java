package com.alergoassist.appointment.infrastructure.adapter.in.rest;

import com.alergoassist.appointment.application.ScheduleService;
import com.alergoassist.appointment.domain.Schedule.ExceptionPeriod;
import com.alergoassist.appointment.domain.Schedule.ExceptionReason;
import com.alergoassist.appointment.domain.Schedule.Window;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ScheduleController.PATH)
class ScheduleController {

    static final String PATH = AppointmentController.PATH + "/schedules/{doctorId}";

    record WindowInput(@NotNull DayOfWeek day, @NotNull LocalTime startAt, @NotNull LocalTime endAt) {
        Window toDomain() {
            return new Window(day, startAt, endAt);
        }
    }
    record ReplaceWindows(@NotNull @Size(max = 224) List<@NotNull @Valid WindowInput> windows) {}
    record ExceptionInput(@NotNull LocalDate date, LocalTime startAt, LocalTime endAt, @NotNull ExceptionReason reasonCode) {}
    record ExceptionView(UUID id, OffsetDateTime startAt, OffsetDateTime endAt, ExceptionReason reasonCode) {}
    record View(UUID doctorId, String timezone, List<Window> windows, List<ExceptionView> exceptions) {}

    private final ScheduleService schedules;
    private final ZoneId zone;

    ScheduleController(ScheduleService schedules, ZoneId appointmentZone) {
        this.schedules = schedules;
        this.zone = appointmentZone;
    }

    @GetMapping
    @Operation(summary = "Read weekly windows and dated exceptions for an authorized doctor")
    View get(@PathVariable UUID doctorId, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        var result = schedules.get(AppointmentRequest.actor(jwt, request), doctorId, dateFrom, dateTo);
        return new View(doctorId, zone.getId(), result.windows(), result.exceptions().stream().map(this::view).toList());
    }

    @PutMapping
    @Operation(summary = "Create or replace weekly schedule windows as an administrator")
    List<Window> replace(@PathVariable UUID doctorId, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                         @Valid @RequestBody ReplaceWindows body) {
        return schedules.replace(AppointmentRequest.actor(jwt, request), doctorId,
                body.windows().stream().map(WindowInput::toDomain).toList());
    }

    @PostMapping("/exceptions")
    @Operation(summary = "Block a day or time interval as an administrator")
    ResponseEntity<ExceptionView> add(@PathVariable UUID doctorId, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                      @Valid @RequestBody ExceptionInput body) {
        var saved = save(doctorId, null, jwt, request, body);
        URI location = URI.create(AppointmentController.PATH + "/schedules/" + doctorId + "/exceptions/" + saved.id());
        return ResponseEntity.created(location).body(saved);
    }

    @PutMapping("/exceptions/{exceptionId}")
    @Operation(summary = "Replace a schedule exception as an administrator")
    ExceptionView replaceException(@PathVariable UUID doctorId, @PathVariable UUID exceptionId,
                                   @AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                   @Valid @RequestBody ExceptionInput body) {
        return save(doctorId, exceptionId, jwt, request, body);
    }

    @DeleteMapping("/exceptions/{exceptionId}")
    @Operation(summary = "Remove a schedule exception as an administrator")
    ResponseEntity<Void> remove(@PathVariable UUID doctorId, @PathVariable UUID exceptionId,
                                @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        schedules.deleteException(AppointmentRequest.actor(jwt, request), doctorId, exceptionId);
        return ResponseEntity.noContent().build();
    }

    private ExceptionView save(UUID doctor, UUID id, Jwt jwt, HttpServletRequest request, ExceptionInput body) {
        return view(schedules.saveException(AppointmentRequest.actor(jwt, request), doctor, id, body.date(),
                body.startAt(), body.endAt(), body.reasonCode()));
    }

    private ExceptionView view(ExceptionPeriod exception) {
        return new ExceptionView(exception.id(), exception.period().startAt().atZone(zone).toOffsetDateTime(),
                exception.period().endAt().atZone(zone).toOffsetDateTime(), exception.reasonCode());
    }
}
