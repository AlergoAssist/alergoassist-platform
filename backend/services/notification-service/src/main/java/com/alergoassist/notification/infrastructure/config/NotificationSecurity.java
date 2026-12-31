package com.alergoassist.notification.infrastructure.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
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
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationSettings.class)
class NotificationSecurity {
    private static final String[] DOCS = {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**"};

    @Bean
    @Order(1)
    SecurityFilterChain notificationInternalFilterChain(HttpSecurity http,
                                                         @Qualifier("notificationServiceJwtDecoder") JwtDecoder decoder) throws Exception {
        var permissions = new JwtGrantedAuthoritiesConverter();
        permissions.setAuthoritiesClaimName("permissions");
        permissions.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(permissions);
        return http.securityMatcher("/internal/v1/notifications/events", "/internal/v1/notifications/reminders/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(converter)))
                .authorizeHttpRequests(a -> a.anyRequest().hasAuthority("NOTIFICATION_EVENT_WRITE"))
                .build();
    }

    @Bean
    SecurityFilterChain notificationFilterChain(HttpSecurity http, NotificationSettings settings, Environment environment,
                                                @Qualifier("notificationJwtDecoder") JwtDecoder decoder) throws Exception {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        boolean local = Set.of(environment.getActiveProfiles()).contains("local");
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .addFilterAt(corsFilter(settings), CorsFilter.class)
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(converter)))
                .authorizeHttpRequests(a -> {
                    if (local && environment.getProperty("springdoc.api-docs.enabled", Boolean.class, false)) a.requestMatchers(DOCS).permitAll();
                    a.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                            .requestMatchers("/api/v1/notifications/admin/**").hasRole("ADMIN")
                            .requestMatchers("/api/v1/notifications/**").authenticated()
                            .anyRequest().denyAll();
                }).build();
    }

    private CorsFilter corsFilter(NotificationSettings settings) {
        var origins = List.of(settings.security().allowedOrigins()).stream().map(String::strip).filter(s -> !s.isBlank()).toList();
        origins.forEach(origin -> { var uri = URI.create(origin); if (uri.getHost() == null || uri.getUserInfo() != null || uri.getPath().length() > 0) throw new IllegalArgumentException("Notification CORS origin must be explicit."); });
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins); cors.setAllowedMethods(List.of("GET", "PATCH", "POST", "OPTIONS"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, "X-Correlation-ID"));
        cors.setExposedHeaders(List.of("X-Correlation-ID")); cors.setAllowCredentials(false); cors.setMaxAge(600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/notifications/**", cors);
        return new CorsFilter(source);
    }

    @Bean
    OpenAPI notificationApi() {
        return new OpenAPI().info(new Info().title("AlergoAssist Notification API").version("1.0"))
                .components(new Components().addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
