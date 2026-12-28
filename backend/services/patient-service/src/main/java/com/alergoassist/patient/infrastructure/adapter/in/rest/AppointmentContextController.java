package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.AppointmentContextService;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.Context;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.Page;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository.PatientName;
import com.alergoassist.patient.domain.model.InvalidPatient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping(value = "/internal/v1/appointments/patients", produces = MediaType.APPLICATION_JSON_VALUE)
class AppointmentContextController {

    private static final Set<String> SEARCH_PARAMETERS = Set.of("page", "size", "search");
    private final AppointmentContextService contexts;

    AppointmentContextController(AppointmentContextService contexts) {
        this.contexts = contexts;
    }

    @Operation(operationId = "searchAppointmentPatientContexts", summary = "Search eligible patients for appointments")
    @GetMapping
    Page search(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                @RequestParam(required = false) String search, @AuthenticationPrincipal Jwt jwt,
                HttpServletRequest request) {
        if (!SEARCH_PARAMETERS.containsAll(request.getParameterMap().keySet())) {
            throw new InvalidPatient("Unknown appointment context search parameter.");
        }
        return contexts.search(page, size, search, PatientRequest.actor(jwt, request));
    }

    @Operation(operationId = "getAppointmentPatientContext", summary = "Read eligible patient context for an appointment")
    @GetMapping("/{id}")
    Context get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new InvalidPatient("Appointment context detail does not accept query parameters.");
        }
        return contexts.get(id, PatientRequest.actor(jwt, request));
    }

    @Operation(operationId = "verifyActivePatientForRescheduling", summary = "Verify patient eligibility for rescheduling",
            description = "A doctor may verify a patient they currently treat or previously treated. The response contains no patient fields.")
    @GetMapping("/{id}/rescheduling-eligibility")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verifyForRescheduling(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        contexts.requireActiveForRescheduling(id, PatientRequest.actor(jwt, request));
    }

    @Operation(operationId = "getAppointmentPatientName", summary = "Read only the patient's name for appointment display")
    @GetMapping("/{id}/display-name")
    PatientName displayName(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return contexts.nameForAppointment(id, PatientRequest.actor(jwt, request));
    }
}
