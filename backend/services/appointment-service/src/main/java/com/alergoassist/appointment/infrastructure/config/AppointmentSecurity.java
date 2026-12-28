package com.alergoassist.appointment.infrastructure.config;

import com.alergoassist.appointment.infrastructure.adapter.in.rest.AppointmentProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.time.ZoneId;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.DefaultCorsProcessor;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AppointmentSettings.class)
class AppointmentSecurity {

    private static final String[] DOCS = {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**"};

    @Bean
    SecurityFilterChain appointmentFilterChain(HttpSecurity http, AppointmentSettings settings,
                                               Environment environment, AppointmentProblems problems) {
        var jwtConverter = new JwtAuthenticationConverter();
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        jwtConverter.setJwtGrantedAuthoritiesConverter(roles);
        AuthenticationEntryPoint unauthenticated = (request, response, failure) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problems.reject(request, response, HttpStatus.UNAUTHORIZED);
        };
        AccessDeniedHandler denied = (request, response, failure) ->
                problems.reject(request, response, HttpStatus.FORBIDDEN);

        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterAt(corsFilter(settings, problems), CorsFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthenticated).accessDeniedHandler(denied))
                .oauth2ResourceServer(oauth -> oauth
                        .authenticationEntryPoint(unauthenticated).accessDeniedHandler(denied)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                .authorizeHttpRequests(auth -> {
                    boolean local = Set.of(environment.getActiveProfiles()).equals(Set.of("local"));
                    if (local && environment.getProperty("springdoc.api-docs.enabled", Boolean.class, false)) {
                        auth.requestMatchers(HttpMethod.GET, DOCS).permitAll();
                    }
                    auth.requestMatchers(DOCS).denyAll()
                            .requestMatchers(HttpMethod.OPTIONS, "/api/v1/appointments", "/api/v1/appointments/**").permitAll()
                            .requestMatchers(HttpMethod.GET, "/actuator/health",
                                    "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                            .requestMatchers("/api/v1/appointments", "/api/v1/appointments/**")
                                .hasAnyRole("ADMIN", "ASSISTANT", "DOCTOR")
                            .anyRequest().denyAll();
                }).build();
    }

    private CorsFilter corsFilter(AppointmentSettings settings, AppointmentProblems problems) {
        List<String> origins = settings.security().allowedOrigins().stream().map(String::strip)
                .filter(origin -> !origin.isEmpty()).toList();
        origins.forEach(this::validateOrigin);

        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "OPTIONS"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE,
                "Idempotency-Key", "X-Correlation-ID"));
        cors.setExposedHeaders(List.of("X-Correlation-ID"));
        cors.setAllowCredentials(false);
        cors.setMaxAge(600L);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/appointments", cors);
        source.registerCorsConfiguration("/api/v1/appointments/**", cors);
        var filter = new CorsFilter(source);
        filter.setCorsProcessor(new DefaultCorsProcessor() {
            @Override
            public boolean processRequest(CorsConfiguration config, HttpServletRequest request, HttpServletResponse response)
                    throws IOException {
                if (super.processRequest(config, request, response)) {
                    return true;
                }
                problems.reject(request, response, HttpStatus.FORBIDDEN);
                return false;
            }

            @Override
            protected void rejectRequest(ServerHttpResponse response) {
                // La respuesta de servlet usa el formato de problema del API.
            }
        });
        return filter;
    }

    private void validateOrigin(String origin) {
        URI uri = URI.create(origin);
        if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || !uri.getPath().isEmpty() || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Appointment CORS origins must be explicit HTTP or HTTPS origins.");
        }
    }

    @Bean
    ZoneId appointmentZone(AppointmentSettings settings) {
        return settings.scheduleZone();
    }

    @Bean
    OpenAPI appointmentApi() {
        String bearer = "bearerAuth";
        return new OpenAPI().info(new Info().title("AlergoAssist Appointment API").version("1.0"))
                .components(new Components().addSecuritySchemes(bearer,
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(bearer));
    }
}
