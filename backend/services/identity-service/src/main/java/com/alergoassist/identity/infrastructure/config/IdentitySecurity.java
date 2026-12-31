package com.alergoassist.identity.infrastructure.config;

import com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason;
import com.alergoassist.identity.domain.exception.IdentityException;
import com.alergoassist.identity.domain.model.Session.Transport;
import com.alergoassist.identity.infrastructure.adapter.in.rest.ApiProblems;
import com.alergoassist.identity.infrastructure.adapter.in.rest.AuthenticationRateLimit;
import com.alergoassist.identity.infrastructure.adapter.in.rest.RefreshTransport;
import com.alergoassist.identity.infrastructure.adapter.in.rest.RequestContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.DefaultCorsProcessor;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
public class IdentitySecurity {
    private static final String AUTH = "/api/v1/auth";
    private static final String CSRF_HEADER = "X-CSRF-Token";
    private static final Set<String> AUTH_ACTIONS = Set.of(AUTH + "/login", AUTH + "/refresh",
            AUTH + "/logout", AUTH + "/logout-all");

    @Bean
    RefreshTransport refreshTransport(IdentitySettings settings, Environment environment, Clock clock) {
        return new RefreshTransport(!(localOnly(environment) && settings.allowInsecureLocalHttp()), clock);
    }

    @Bean
    SecurityFilterChain identityFilterChain(HttpSecurity http, IdentitySettings settings, Environment environment,
                                            RefreshTransport transport, ApiProblems problems, Clock clock,
                                            @Qualifier("identityJwtDecoder") JwtDecoder decoder) throws Exception {
        if (!localOnly(environment) && settings.allowedOrigins().stream().anyMatch(origin -> origin.startsWith("http:"))
                && !settings.allowAcademicHttpOrigin()) {
            throw new IllegalArgumentException("CORS origins must use HTTPS outside the local profile unless the academic HTTP origin is explicitly enabled.");
        }
        var cookieCsrf = new CookieCsrfTokenRepository();
        cookieCsrf.setCookieName(transport.secure() ? "__Host-identity-csrf" : "identity-csrf");
        cookieCsrf.setHeaderName(CSRF_HEADER);
        cookieCsrf.setCookieCustomizer(cookie -> cookie.path("/").secure(transport.secure())
                .httpOnly(true).sameSite("Strict"));
        var limiter = new AuthenticationRateLimit(settings.rateLimitRequests(), settings.rateLimitClients(),
                settings.rateLimitWindow(), clock);

        RequestMatcher authPost = new OrRequestMatcher(AUTH_ACTIONS.stream()
                .<RequestMatcher>map(path -> PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, path))
                .toList());
        var paths = PathPatternRequestMatcher.withDefaults();
        RequestMatcher health = paths.matcher(HttpMethod.GET, "/actuator/health/**");
        RequestMatcher protectedTransport = new OrRequestMatcher(paths.matcher("/api/**"),
                paths.matcher("/internal/**"), paths.matcher("/actuator/**"));
        var denied = (org.springframework.security.web.access.AccessDeniedHandler) (request, response, exception) -> {
            problems.auditDenial(request, Reason.AUTHORIZATION_OR_CSRF);
            problems.reject(request, response, HttpStatus.FORBIDDEN, "Access denied.");
        };
        var unauthenticated = (org.springframework.security.web.AuthenticationEntryPoint) (request, response, exception) -> {
            problems.auditDenial(request, Reason.BEARER_REJECTED);
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problems.reject(request, response, HttpStatus.UNAUTHORIZED, "Authentication failed.");
        };
        return http
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        if (transport.secure() && !request.isSecure()
                                && protectedTransport.matches(request) && !health.matches(request)) {
                            problems.auditDenial(request, Reason.INSECURE_HTTP);
                            problems.reject(request, response, HttpStatus.FORBIDDEN, "HTTPS is required.");
                            return;
                        }
                        chain.doFilter(request, response);
                    }
                }, CorsFilter.class)
                .addFilterAt(corsFilter(settings, problems), CorsFilter.class)
                .csrf(config -> config.csrfTokenRepository(cookieCsrf)
                        .csrfTokenRequestHandler(new XorCsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(request -> authPost.matches(request)
                                && transport.transport(request) == Transport.WEB))
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        if (authPost.matches(request)) {
                            long retry = limiter.retryAfter(request.getRemoteAddr());
                            if (retry > 0) {
                                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retry));
                                problems.auditDenial(request, Reason.RATE_LIMIT);
                                problems.reject(request, response, HttpStatus.TOO_MANY_REQUESTS,
                                        "Too many authentication requests.");
                                return;
                            }
                            try {
                                transport.transport(request);
                            } catch (IdentityException exception) {
                                problems.auditDenial(request, Reason.REFRESH_TRANSPORT);
                                problems.reject(request, response, HttpStatus.FORBIDDEN, exception.getMessage());
                                return;
                            }
                        }
                        chain.doFilter(request, response);
                    }
                }, CsrfFilter.class)
                .addFilterAfter(new OncePerRequestFilter() {
                    private final RequestMatcher profile = PathPatternRequestMatcher.withDefaults()
                            .matcher(HttpMethod.GET, AUTH + "/me");

                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        if (profile.matches(request)) {
                            CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                            response.setHeader(CSRF_HEADER, token.getToken());
                            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                        }
                        chain.doFilter(request, response);
                    }
                }, CsrfFilter.class)
                .sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(config -> config.disable())
                .logout(config -> config.disable())
                .exceptionHandling(config -> config.accessDeniedHandler(denied).authenticationEntryPoint(unauthenticated))
                .oauth2ResourceServer(config -> config.authenticationEntryPoint(unauthenticated).accessDeniedHandler(denied)
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(authorities())))
                .authorizeHttpRequests(auth -> {
                    if (localOnly(environment) && settings.swaggerEnabled()) {
                        auth.requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**")
                                .permitAll();
                    }
                    auth.requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**")
                            .denyAll()
                            .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                            .requestMatchers("/actuator/**").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.POST, AUTH + "/login", AUTH + "/refresh").permitAll()
                            .requestMatchers(HttpMethod.POST, "/internal/v1/auth/service-token", "/internal/v1/auth/service-token/notification-contact",
                                    "/internal/v1/auth/service-token/notification-staff").permitAll()
                            .requestMatchers(HttpMethod.POST, AUTH + "/logout", AUTH + "/logout-all").authenticated()
                            .requestMatchers(HttpMethod.GET, AUTH + "/me").authenticated()
                            .requestMatchers(HttpMethod.GET, "/internal/v1/appointments/doctors/{id}/verification")
                                .hasAuthority("APPOINTMENT_DOCTOR_VERIFY")
                            .requestMatchers(HttpMethod.GET, "/internal/v1/users/{id}/verification")
                                .access((authentication, context) -> {
                                    var granted = authentication.get().getAuthorities();
                                    return new org.springframework.security.authorization.AuthorizationDecision(
                                            granted.contains(new SimpleGrantedAuthority("DOCTOR_VERIFY"))
                                            && granted.contains(new SimpleGrantedAuthority("PATIENT_ASSIGN")));
                                })
                            .requestMatchers(HttpMethod.GET, "/internal/v1/users/notification-staff")
                                .hasAuthority("NOTIFICATION_STAFF_READ")
                            .requestMatchers(HttpMethod.GET, "/api/v1/users/doctors").hasAuthority("DOCTOR_LIST")
                            .requestMatchers(HttpMethod.POST, "/api/v1/users", "/api/v1/users/active-directory")
                                .hasAuthority("USER_CREATE")
                            .requestMatchers(HttpMethod.GET, "/api/v1/users", "/api/v1/users/{id}").hasAuthority("USER_READ")
                            .requestMatchers(HttpMethod.PUT, "/api/v1/users/me/password").authenticated()
                            .requestMatchers(HttpMethod.PUT, "/api/v1/users/{id}").hasAuthority("USER_UPDATE")
                            .requestMatchers(HttpMethod.PATCH, "/api/v1/users/{id}/status").hasAuthority("USER_STATUS_UPDATE")
                            .requestMatchers(HttpMethod.PUT, "/api/v1/users/{id}/roles").hasAuthority("ROLE_ASSIGN")
                            .requestMatchers(HttpMethod.GET, "/api/v1/roles", "/api/v1/roles/{id}").hasAuthority("ROLE_READ")
                            .requestMatchers(HttpMethod.GET, "/api/v1/permissions").hasAuthority("PERMISSION_READ")
                            .anyRequest().denyAll();
                }).build();
    }

    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain notificationStaffFilterChain(HttpSecurity http,
                                                     @Qualifier("identityNotificationStaffJwtDecoder") JwtDecoder decoder)
            throws Exception {
        var permissions = new org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter();
        permissions.setAuthoritiesClaimName("permissions");
        permissions.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(permissions);
        return http.securityMatcher("/internal/v1/users/notification-staff")
                .sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(config -> config.disable()).requestCache(config -> config.disable())
                .oauth2ResourceServer(config -> config.jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)))
                .authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.GET, "/internal/v1/users/notification-staff")
                        .hasAuthority("NOTIFICATION_STAFF_READ"))
                .build();
    }

    private JwtAuthenticationConverter authorities() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> Stream.concat(
                jwt.getClaimAsStringList("permissions").stream(),
                jwt.getClaimAsStringList("roles").stream().map(role -> "ROLE_" + role))
                .<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
        return converter;
    }

    private CorsConfigurationSource cors(IdentitySettings settings) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(settings.allowedOrigins());
        cors.setAllowCredentials(true);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "OPTIONS"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, CSRF_HEADER,
                RefreshTransport.WEB_BEARER_HEADER, RequestContext.HEADER));
        cors.setExposedHeaders(List.of(CSRF_HEADER, RequestContext.HEADER, HttpHeaders.LOCATION, HttpHeaders.RETRY_AFTER));
        cors.setMaxAge(600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", cors);
        return source;
    }

    private CorsFilter corsFilter(IdentitySettings settings, ApiProblems problems) {
        CorsFilter filter = new CorsFilter(cors(settings));
        filter.setCorsProcessor(new DefaultCorsProcessor() {
            @Override
            public boolean processRequest(CorsConfiguration config, HttpServletRequest request,
                                          HttpServletResponse response) throws IOException {
                if (super.processRequest(config, request, response)) {
                    return true;
                }
                problems.auditDenial(request, Reason.CORS);
                problems.reject(request, response, HttpStatus.FORBIDDEN, "Access denied.");
                return false;
            }

            @Override
            protected void rejectRequest(ServerHttpResponse response) {
                // The servlet-level handler writes the same problem format as the rest of the API.
            }
        });
        return filter;
    }

    private boolean localOnly(Environment environment) {
        return Set.of(environment.getActiveProfiles()).equals(Set.of("local"));
    }
}
