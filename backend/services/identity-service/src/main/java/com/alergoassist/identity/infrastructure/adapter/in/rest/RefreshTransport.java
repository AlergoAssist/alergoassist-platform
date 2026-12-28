package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.Session.Transport;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

public class RefreshTransport {
    public static final String CLIENT_HEADER = "X-Identity-Client";
    public static final String WEB_BEARER_HEADER = "X-Alergoassist-Web-Bearer";
    public static final String WEB_BEARER_CLIENT = "1";
    private final boolean secure;
    private final Clock clock;

    public RefreshTransport(boolean secure, Clock clock) {
        this.secure = secure;
        this.clock = clock;
    }

    public String cookieName() {
        return secure ? "__Host-identity-refresh" : "identity-refresh";
    }

    public Optional<String> refreshCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return Optional.empty();
        }
        return Arrays.stream(request.getCookies()).filter(cookie -> cookieName().equals(cookie.getName()))
                .map(Cookie::getValue).findFirst();
    }

    public Transport transport(HttpServletRequest request) {
        String client = request.getHeader(CLIENT_HEADER);
        String webBearer = request.getHeader(WEB_BEARER_HEADER);
        if (WEB_BEARER_CLIENT.equals(webBearer)) {
            if (request.getHeader("Origin") == null || request.getHeader("Cookie") != null
                    || request.getCookies() != null) {
                throw IdentityException.forbidden();
            }
            return Transport.NATIVE;
        }
        if (client == null) {
            return Transport.WEB;
        }
        if (!"native".equals(client) || request.getHeader("Origin") != null
                || request.getHeader("Referer") != null || request.getHeader("Cookie") != null
                || request.getCookies() != null
                || java.util.Collections.list(request.getHeaderNames()).stream()
                        .anyMatch(name -> name.regionMatches(true, 0, "Sec-Fetch-", 0, 10))) {
            throw IdentityException.forbidden();
        }
        return Transport.NATIVE;
    }

    public void write(HttpServletResponse response, String value, Instant expiry) {
        Duration lifetime = Duration.between(clock.instant(), expiry);
        ResponseCookie cookie = ResponseCookie.from(cookieName(), value)
                .path("/").httpOnly(true).secure(secure).sameSite("Strict")
                .maxAge(lifetime.isNegative() ? Duration.ZERO : lifetime).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clear(HttpServletResponse response) {
        write(response, "", clock.instant());
    }

    public boolean secure() {
        return secure;
    }
}
