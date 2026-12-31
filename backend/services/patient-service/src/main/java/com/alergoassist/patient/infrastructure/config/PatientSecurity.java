package com.alergoassist.patient.infrastructure.config;

import com.alergoassist.patient.application.RequestActor;
import com.alergoassist.patient.infrastructure.adapter.in.rest.PatientProblems;
import com.alergoassist.patient.infrastructure.adapter.in.rest.PatientRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.DefaultCorsProcessor;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration(proxyBeanMethods = false)
class PatientSecurity {

    private static final String PATIENTS = "/api/v1/patients";
    private static final String PATIENT = PATIENTS + "/{id}";

    @Bean
    @Order(2)
    SecurityFilterChain patientFilterChain(HttpSecurity http, PatientJwtConfiguration.Settings settings,
                                           @org.springframework.beans.factory.annotation.Qualifier("patientJwtDecoder")
                                           org.springframework.security.oauth2.jwt.JwtDecoder decoder,
                                           Environment environment, PatientProblems problems) {
        AuthenticationEntryPoint unauthenticated = (request, response, failure) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problems.reject(request, response, HttpStatus.UNAUTHORIZED, "Authentication failed.");
        };
        AccessDeniedHandler denied = (request, response, failure) ->
                problems.reject(request, response, HttpStatus.FORBIDDEN, "Access denied.");

        var jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(jwt -> jwt.getClaimAsStringList("roles").stream()
                .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList());

        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .csrf(csrf -> csrf.ignoringRequestMatchers(PATIENTS, PATIENTS + "/**"))
                .addFilterAt(corsFilter(settings, problems), CorsFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthenticated).accessDeniedHandler(denied))
                .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(unauthenticated).accessDeniedHandler(denied)
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(jwtConverter)))
                .authorizeHttpRequests(requests -> {
                    if (environment.getProperty("springdoc.api-docs.enabled", Boolean.class, false)) {
                        var swagger = requests.requestMatchers("/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**");
                        if (environment.matchesProfiles("local")) {
                            swagger.permitAll();
                        } else {
                            swagger.hasRole("ADMIN");
                        }
                    }
                    requests.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                    "/actuator/health/readiness").permitAll()
                            .requestMatchers(HttpMethod.GET, "/actuator/prometheus").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.GET, "/internal/v1/appointments/patients",
                                    "/internal/v1/appointments/patients/{id}",
                                    "/internal/v1/appointments/patients/{id}/rescheduling-eligibility",
                                    "/internal/v1/appointments/patients/{id}/display-name")
                            .access(allowed(RequestActor::canReadAppointmentContext))
                            .requestMatchers(HttpMethod.POST, PATIENTS).access(allowed(actor -> actor.canAssist("PATIENT_CREATE")))
                            .requestMatchers(HttpMethod.GET, PATIENTS, PATIENT).access(allowed(RequestActor::canReadPatients))
                            .requestMatchers(HttpMethod.PUT, PATIENT).access(allowed(actor -> actor.canAssist("PATIENT_UPDATE")))
                            .requestMatchers(HttpMethod.PATCH, PATIENT + "/status")
                            .access(allowed(actor -> actor.canAssist("PATIENT_UPDATE")))
                            .requestMatchers(HttpMethod.PUT, PATIENT + "/assignment")
                            .access(allowed(RequestActor::canAssignPatients))
                            .requestMatchers(HttpMethod.GET, PATIENT + "/assignments")
                            .access(allowed(actor -> actor.canAssist("PATIENT_READ")))
                            .requestMatchers(PATIENTS, PATIENTS + "/**").authenticated()
                            .anyRequest().denyAll();
                })
                .build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain notificationContactFilterChain(HttpSecurity http,
            @org.springframework.beans.factory.annotation.Qualifier("patientServiceJwtDecoder") org.springframework.security.oauth2.jwt.JwtDecoder decoder) throws Exception {
        var permissions = new JwtGrantedAuthoritiesConverter(); permissions.setAuthoritiesClaimName("permissions"); permissions.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter(); converter.setJwtGrantedAuthoritiesConverter(permissions);
        return http.securityMatcher("/internal/v1/notifications/patients/**").csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(converter)))
                .authorizeHttpRequests(a -> a.anyRequest().hasAuthority("PATIENT_NOTIFICATION_EMAIL_READ")).build();
    }

    private AuthorizationManager<RequestAuthorizationContext> allowed(Predicate<RequestActor> predicate) {
        return (authentication, context) -> new AuthorizationDecision(
                authentication.get().getPrincipal() instanceof Jwt jwt
                        && predicate.test(PatientRequest.actor(jwt, context.getRequest())));
    }

    private CorsFilter corsFilter(PatientJwtConfiguration.Settings settings, PatientProblems problems) {
        List<String> origins = settings.allowedOrigins().stream().map(String::strip)
                .filter(origin -> !origin.isEmpty()).toList();
        origins.forEach(this::validateOrigin);

        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "OPTIONS"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, PatientRequest.HEADER));
        cors.setExposedHeaders(List.of(HttpHeaders.LOCATION, PatientRequest.HEADER));
        cors.setAllowCredentials(false);
        cors.setMaxAge(600L);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(PATIENTS, cors);
        source.registerCorsConfiguration(PATIENTS + "/**", cors);
        var filter = new CorsFilter(source);
        filter.setCorsProcessor(new DefaultCorsProcessor() {
            @Override
            public boolean processRequest(CorsConfiguration config, HttpServletRequest request, HttpServletResponse response)
                    throws IOException {
                if (super.processRequest(config, request, response)) {
                    return true;
                }
                problems.reject(request, response, HttpStatus.FORBIDDEN, "Origin is not allowed.");
                return false;
            }

            @Override
            protected void rejectRequest(ServerHttpResponse response) {
                // The servlet response uses the same problem format as the API.
            }
        });
        return filter;
    }

    private void validateOrigin(String origin) {
        URI uri = URI.create(origin);
        if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || !uri.getPath().isEmpty() || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Patient CORS origins must be explicit HTTP or HTTPS origins.");
        }
    }
}
