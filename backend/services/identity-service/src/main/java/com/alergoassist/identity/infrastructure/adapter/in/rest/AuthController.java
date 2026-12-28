package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.port.in.Actor;
import com.alergoassist.identity.application.port.in.AuthenticationUseCase;
import com.alergoassist.identity.application.port.in.AuthenticationUseCase.Tokens;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.Session.Transport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import static com.alergoassist.identity.infrastructure.adapter.in.rest.IdentityDtos.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthenticationUseCase identity;
    private final RefreshTransport transport;

    public AuthController(AuthenticationUseCase identity, RefreshTransport transport) {
        this.identity = identity;
        this.transport = transport;
    }

    @PostMapping(path = "/login", consumes = "application/json")
    @Operation(summary = "Authenticate with username and password")
    TokenResponse login(@Valid @RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
        Transport mode = transport.transport(request);
        Tokens tokens = identity.login(body.username(), body.password(), mode, RequestContext.from(request));
        return tokenResponse(tokens, mode, response);
    }

    @PostMapping(path = "/refresh", consumes = "application/json")
    @Operation(summary = "Rotate a refresh token and issue a new access token")
    TokenResponse refresh(@Valid @RequestBody(required = false) Refresh body, HttpServletRequest request,
                          HttpServletResponse response) {
        Transport mode = transport.transport(request);
        String refresh = body == null ? null : body.refreshToken();
        if (mode == Transport.WEB) {
            if (refresh != null) {
                throw IdentityException.forbidden();
            }
            refresh = transport.refreshCookie(request).orElse("");
        }
        refresh = refresh != null && refresh.matches("[A-Za-z0-9_-]{43}") ? refresh : "";
        Tokens tokens = identity.refresh(refresh, mode, RequestContext.from(request));
        return tokenResponse(tokens, mode, response);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke the current session", responses = @ApiResponse(responseCode = "204"))
    void logout(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, HttpServletResponse response) {
        identity.logout(actor(jwt), false, RequestContext.from(request));
        if (transport.refreshCookie(request).isPresent()) {
            transport.clear(response);
        }
    }

    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke all sessions for the authenticated user", responses = @ApiResponse(responseCode = "204"))
    void logoutAll(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, HttpServletResponse response) {
        identity.logout(actor(jwt), true, RequestContext.from(request));
        if (transport.refreshCookie(request).isPresent()) {
            transport.clear(response);
        }
    }

    @GetMapping("/me")
    @Operation(summary = "Retrieve the authenticated profile and initialize web CSRF protection")
    UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return UserResponse.from(identity.me(actor(jwt)));
    }

    static Actor actor(Jwt jwt) {
        return new Actor(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getClaimAsString("sid")),
                Set.copyOf(jwt.getClaimAsStringList("permissions")));
    }

    private TokenResponse tokenResponse(Tokens tokens, Transport mode, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (mode == Transport.WEB) {
            transport.write(response, tokens.refreshToken(), tokens.sessionExpiresAt());
        }
        return new TokenResponse(tokens.accessToken(), "Bearer", tokens.accessExpiresAt(), tokens.sessionExpiresAt(),
                mode == Transport.NATIVE ? tokens.refreshToken() : null);
    }
}
