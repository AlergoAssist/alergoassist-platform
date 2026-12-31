package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.port.in.UserManagementUseCase.Profile;
import com.alergoassist.identity.application.port.in.UserManagementUseCase.UserPage;
import com.alergoassist.identity.domain.model.AuthProvider;
import com.alergoassist.identity.domain.model.Permission;
import com.alergoassist.identity.domain.model.Role;
import com.alergoassist.identity.domain.model.User;
import com.alergoassist.identity.domain.model.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class IdentityDtos {
    private IdentityDtos() {}

    public record Login(@NotBlank @Size(max = 100) String username,
                        @NotBlank @Size(max = 128) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String password) {
        @Override
        public String toString() { return "Login"; }
    }

    public record Refresh(@Pattern(regexp = "[A-Za-z0-9_-]{43}")
                          @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String refreshToken) {
        @Override
        public String toString() { return "Refresh"; }
    }

    public record TokenResponse(String accessToken, String tokenType, Instant accessExpiresAt,
                                Instant sessionExpiresAt, @JsonInclude(JsonInclude.Include.NON_NULL) String refreshToken) {
        @Override
        public String toString() { return "TokenResponse[accessExpiresAt=" + accessExpiresAt + "]"; }
    }

    public record CreateUser(@NotBlank @Size(max = 100) String firstName,
                             @NotBlank @Size(max = 100) String lastName,
                             @NotBlank @Size(max = 254) String email,
                             @NotBlank @Size(max = 100) String username,
                             @NotBlank @Size(min = 15, max = 128)
                             @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String password,
                             @NotEmpty @Size(max = 4) Set<@NotBlank @Size(max = 50) String> roles) {
        Profile profile() { return new Profile(firstName, lastName, email, username); }

        @Override
        public String toString() { return "CreateUser"; }
    }

    public record CreateDirectoryUser(@NotBlank @Size(max = 100) String firstName,
                                      @NotBlank @Size(max = 100) String lastName,
                                      @NotBlank @Size(max = 254) String email,
                                      @NotBlank @Size(max = 100) String username,
                                      @NotBlank @Size(max = 254) String directoryAccount,
                                      @NotEmpty @Size(max = 4) Set<@NotBlank @Size(max = 50) String> roles) {
        Profile profile() { return new Profile(firstName, lastName, email, username); }
    }

    public record UpdateUser(@NotBlank @Size(max = 100) String firstName,
                             @NotBlank @Size(max = 100) String lastName,
                             @NotBlank @Size(max = 254) String email,
                             @NotBlank @Size(max = 100) String username) {
        Profile profile() { return new Profile(firstName, lastName, email, username); }
    }

    public record StatusChange(@NotNull UserStatus status) {}
    public record RolesChange(@NotNull @Size(max = 4) Set<@NotBlank @Size(max = 50) String> roles) {}

    public record PasswordChange(@NotBlank @Size(max = 128)
                                 @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String currentPassword,
                                 @NotBlank @Size(min = 15, max = 128)
                                 @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String newPassword) {
        @Override
        public String toString() { return "PasswordChange"; }
    }

    public record UserResponse(UUID id, String firstName, String lastName, String email, String username,
                               AuthProvider authProvider, UserStatus status, List<String> roles,
                               Instant lastLoginAt, Instant createdAt, Instant updatedAt) {
        static UserResponse from(User user) {
            return new UserResponse(user.id(), user.firstName(), user.lastName(), user.email(), user.username(),
                    user.provider(), user.status(), user.roles().stream().sorted().toList(),
                    user.lastLoginAt(), user.createdAt(), user.updatedAt());
        }
    }

    public record Doctor(UUID id, String firstName, String lastName) {
        static Doctor from(User user) {
            return new Doctor(user.id(), user.firstName(), user.lastName());
        }
    }

    public record DoctorVerification(UUID id, UserStatus status, List<String> roles, String firstName, String lastName) {}

    public record RoleResponse(UUID id, String name, String description, List<String> permissions) {
        static RoleResponse from(Role role) {
            return new RoleResponse(role.id(), role.name(), role.description(),
                    role.permissions().stream().sorted().toList());
        }
    }

    public record PermissionResponse(UUID id, String code, String description) {
        static PermissionResponse from(Permission permission) {
            return new PermissionResponse(permission.id(), permission.code(), permission.description());
        }
    }

    public record PageResponse<T>(List<T> content, int page, int size, long totalElements) {
        static <T> PageResponse<T> from(UserPage page, java.util.function.Function<User, T> mapper) {
            return new PageResponse<>(page.content().stream().map(mapper).toList(),
                    page.page(), page.size(), page.totalElements());
        }
    }
}
