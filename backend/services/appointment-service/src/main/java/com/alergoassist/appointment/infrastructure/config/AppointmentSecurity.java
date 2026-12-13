package com.alergoassist.appointment.infrastructure.config;

import com.alergoassist.appointment.infrastructure.adapter.in.rest.AppointmentProblems;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.time.ZoneId;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AppointmentSettings.class)
class AppointmentSecurity {

    private static final String[] DOCS = {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**"};

    @Bean
    SecurityFilterChain appointmentFilterChain(HttpSecurity http, Environment environment, AppointmentProblems problems) {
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
                            .requestMatchers(HttpMethod.GET, "/actuator/health",
                                    "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                            .requestMatchers("/api/v1/appointments", "/api/v1/appointments/**")
                                .hasAnyRole("ADMIN", "ASSISTANT", "DOCTOR")
                            .anyRequest().denyAll();
                }).build();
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
