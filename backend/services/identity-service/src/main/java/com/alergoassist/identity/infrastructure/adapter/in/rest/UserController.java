package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.port.in.UserManagementUseCase;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserFilter;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import static com.alergoassist.identity.infrastructure.adapter.in.rest.AuthController.actor;
import static com.alergoassist.identity.infrastructure.adapter.in.rest.IdentityDtos.*;

@RestController
public class UserController {
    private static final String USERS = "/api/v1/users";
    private final UserManagementUseCase identity;
    private final RefreshTransport transport;

    public UserController(UserManagementUseCase identity, RefreshTransport transport) {
        this.identity = identity;
        this.transport = transport;
    }

    @PostMapping(USERS)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a local user with assigned roles")
    ResponseEntity<UserResponse> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateUser body,
                                        HttpServletRequest request) {
        User user = identity.create(actor(jwt), body.profile(), body.password(), body.roles(), RequestContext.from(request));
        return ResponseEntity.created(URI.create(USERS + "/" + user.id())).body(UserResponse.from(user));
    }

    @PostMapping(USERS + "/active-directory")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a user linked to an Active Directory account with explicit application roles")
    ResponseEntity<UserResponse> createDirectory(@AuthenticationPrincipal Jwt jwt,
                                                 @Valid @RequestBody CreateDirectoryUser body,
                                                 HttpServletRequest request) {
        User user = identity.createDirectory(actor(jwt), body.profile(), body.directoryAccount(), body.roles(),
                RequestContext.from(request));
        return ResponseEntity.created(URI.create(USERS + "/" + user.id())).body(UserResponse.from(user));
    }

    @GetMapping(USERS)
    @Operation(summary = "List users with optional status, role and search filters")
    PageResponse<UserResponse> users(@RequestParam(required = false) UserStatus status,
                                     @RequestParam(required = false) @Pattern(regexp = "[A-Z_]{1,50}") String role,
                                     @RequestParam(required = false) @Size(max = 254) String search,
                                     @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
                                     @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.from(identity.users(new UserFilter(status, role, search, page, size)), UserResponse::from);
    }

    @GetMapping(USERS + "/{id}")
    @Operation(summary = "Retrieve a user by ID")
    UserResponse user(@PathVariable UUID id) {
        return UserResponse.from(identity.user(id));
    }

    @PutMapping(USERS + "/{id}")
    @Operation(summary = "Replace a user's profile data")
    UserResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                        @Valid @RequestBody UpdateUser body, HttpServletRequest request) {
        return UserResponse.from(identity.update(actor(jwt), id, body.profile(), RequestContext.from(request)));
    }

    @PatchMapping(USERS + "/{id}/status")
    @Operation(summary = "Activate or deactivate a user")
    UserResponse status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                        @Valid @RequestBody StatusChange body, HttpServletRequest request) {
        return UserResponse.from(identity.changeStatus(actor(jwt), id, body.status(), RequestContext.from(request)));
    }

    @PutMapping(USERS + "/{id}/roles")
    @Operation(summary = "Replace a user's role assignments")
    UserResponse roles(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                       @Valid @RequestBody RolesChange body, HttpServletRequest request) {
        return UserResponse.from(identity.changeRoles(actor(jwt), id, body.roles(), RequestContext.from(request)));
    }

    @PutMapping(USERS + "/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Change the current user's local password", responses = @ApiResponse(responseCode = "204"))
    void password(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PasswordChange body,
                  HttpServletRequest request, HttpServletResponse response) {
        identity.changePassword(actor(jwt), body.currentPassword(), body.newPassword(), RequestContext.from(request));
        if (transport.refreshCookie(request).isPresent()) {
            transport.clear(response);
        }
    }

    @GetMapping(USERS + "/doctors")
    @Operation(summary = "List active doctors")
    PageResponse<Doctor> doctors(@RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
                                 @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.from(identity.users(new UserFilter(UserStatus.ACTIVE, "DOCTOR", null, page, size)), Doctor::from);
    }

    @GetMapping("/internal/v1/users/{id}/verification")
    @Operation(summary = "Verify a doctor's status for patient assignment")
    DoctorVerification verification(@PathVariable UUID id) {
        User user = identity.user(id);
        List<String> roles = user.roles().contains("DOCTOR") ? List.of("DOCTOR") : List.of();
        return new DoctorVerification(user.id(), user.status(), roles, user.firstName(), user.lastName());
    }

    @GetMapping("/internal/v1/users/notification-staff")
    @Operation(summary = "List active assistant and nurse identifiers for Notification fanout")
    StaffRecipients notificationStaff() {
        var ids = new java.util.LinkedHashSet<UUID>();
        for (String role : List.of("ASSISTANT", "NURSE")) {
            int page = 0;
            UserManagementUseCase.UserPage result;
            do {
                result = identity.users(new UserFilter(UserStatus.ACTIVE, role, null, page, 100));
                result.content().stream().map(User::id).forEach(ids::add);
                page++;
            } while (!result.content().isEmpty() && page * 100 < result.totalElements() && page < 10000);
        }
        return new StaffRecipients(List.copyOf(ids));
    }

    record StaffRecipients(List<UUID> recipientIds) { }

    @GetMapping("/internal/v1/appointments/doctors/{id}/verification")
    @Operation(summary = "Verify an active doctor for an appointment")
    DoctorVerification appointmentVerification(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        boolean staff = roles.contains("ADMIN") || roles.contains("ASSISTANT");
        if (!staff && !(roles.contains("DOCTOR") && id.toString().equals(jwt.getSubject()))) {
            throw IdentityException.forbidden();
        }
        DoctorVerification doctor = verification(id);
        if (doctor.status() != UserStatus.ACTIVE || doctor.roles().isEmpty()) {
            throw IdentityException.notFound();
        }
        return doctor;
    }
}
