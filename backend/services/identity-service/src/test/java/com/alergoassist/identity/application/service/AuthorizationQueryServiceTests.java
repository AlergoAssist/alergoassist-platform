package com.alergoassist.identity.application.service;

import com.alergoassist.identity.application.port.out.AuthorizationStore;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.Role;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthorizationQueryServiceTests {
    @Test
    void resolvesOneRoleAndReportsMissingRoles() {
        var authorization = mock(AuthorizationStore.class);
        var service = new AuthorizationQueryService(authorization);
        var role = new Role(UUID.randomUUID(), "DOCTOR", "Doctor", Set.of("PATIENT_READ"));
        UUID missing = UUID.randomUUID();
        when(authorization.role(role.id())).thenReturn(Optional.of(role));
        when(authorization.role(missing)).thenReturn(Optional.empty());

        assertThat(service.role(role.id())).isEqualTo(role);
        assertThatExceptionOfType(IdentityException.class).isThrownBy(() -> service.role(missing))
                .satisfies(error -> assertThat(error.kind()).isEqualTo(IdentityException.Kind.NOT_FOUND));
    }
}
