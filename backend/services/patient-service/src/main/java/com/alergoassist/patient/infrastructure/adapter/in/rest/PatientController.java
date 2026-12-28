package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.AssignmentService;
import com.alergoassist.patient.application.PatientQuery;
import com.alergoassist.patient.application.PatientQuery.SortField;
import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.PatientStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping(value = PatientController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
class PatientController {

    static final String PATH = "/api/v1/patients";
    private static final Set<String> LIST_PARAMETERS = Set.of("page", "size", "sort", "search", "status", "doctorId");
    private final PatientService patients;
    private final AssignmentService assignments;

    PatientController(PatientService patients, AssignmentService assignments) {
        this.patients = patients;
        this.assignments = assignments;
    }

    @Operation(operationId = "createPatient", summary = "Register patient")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<PatientDtos.PatientAdministrative> create(@RequestBody PatientDtos.PatientCreate body,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var view = patients.register(body.details(), PatientRequest.actor(jwt, request));
        URI location = URI.create(PATH + "/" + view.patient().id());
        return ResponseEntity.created(location).body(PatientDtos.administrative(view));
    }

    @Operation(operationId = "listPatients", summary = "List scoped patients")
    @GetMapping
    PatientDtos.PatientPage list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "lastName,asc") String sort, @RequestParam(required = false) String search,
            @RequestParam(required = false) PatientStatus status, @RequestParam(required = false) UUID doctorId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (!LIST_PARAMETERS.containsAll(request.getParameterMap().keySet())) {
            throw new InvalidPatient("Unknown patient list parameter.");
        }
        String[] fields = sort.split(",", -1);
        if (fields.length != 2 || !("asc".equals(fields[1]) || "desc".equals(fields[1]))) {
            throw new InvalidPatient("Sort must specify one supported field and an asc or desc direction.");
        }
        SortField sortField = switch (fields[0]) {
            case "firstName" -> SortField.FIRST_NAME;
            case "lastName" -> SortField.LAST_NAME;
            case "createdAt" -> SortField.CREATED_AT;
            default -> throw new InvalidPatient("Sort field is unsupported.");
        };

        var result = patients.search(new PatientQuery(page, size, search, status, doctorId, sortField,
                "desc".equals(fields[1])), PatientRequest.actor(jwt, request));
        return new PatientDtos.PatientPage(result.content().stream().map(PatientDtos::from).toList(),
                result.page(), result.size(), result.totalElements(), result.totalPages());
    }

    @Operation(operationId = "getPatient", summary = "Get scoped patient")
    @GetMapping("/{id}")
    PatientDtos.PatientResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return PatientDtos.from(patients.get(id, PatientRequest.actor(jwt, request)));
    }

    @Operation(operationId = "updatePatient", summary = "Replace patient demographics")
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    PatientDtos.PatientAdministrative update(@PathVariable UUID id, @RequestBody PatientDtos.PatientUpdate body,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return PatientDtos.administrative(patients.update(id, body.details(), body.version(),
                PatientRequest.actor(jwt, request)));
    }

    @Operation(operationId = "changePatientStatus", summary = "Change patient status")
    @PatchMapping(path = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    PatientDtos.PatientAdministrative status(@PathVariable UUID id, @RequestBody PatientDtos.PatientStatusUpdate body,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return PatientDtos.administrative(patients.changeStatus(id, body.status(), body.reason(), body.version(),
                PatientRequest.actor(jwt, request)));
    }

    @Operation(operationId = "assignDoctor", summary = "Assign or reassign doctor")
    @PutMapping(path = "/{id}/assignment", consumes = MediaType.APPLICATION_JSON_VALUE)
    PatientDtos.AssignmentResult assign(@PathVariable UUID id, @RequestBody PatientDtos.AssignmentRequest body,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var command = new AssignmentService.Command(body.doctorId(), body.reason(), body.version());
        var result = assignments.assign(id, command, PatientRequest.actor(jwt, request), jwt.getTokenValue());
        return new PatientDtos.AssignmentResult(PatientDtos.assignment(result.assignment()), result.version());
    }

    @Operation(operationId = "listAssignments", summary = "List assignment history")
    @GetMapping("/{id}/assignments")
    PatientDtos.AssignmentPage history(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var history = assignments.history(id, page, size, PatientRequest.actor(jwt, request));
        return new PatientDtos.AssignmentPage(history.content().stream().map(PatientDtos::assignment).toList(),
                history.page(), history.size(), history.totalElements(), history.totalPages());
    }
}
