package com.alergoassist.identity.infrastructure.config;

import com.alergoassist.identity.infrastructure.adapter.in.rest.AuthController;
import com.alergoassist.identity.infrastructure.adapter.in.rest.AuthorizationController;
import com.alergoassist.identity.infrastructure.adapter.in.rest.UserController;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("local")
@ConditionalOnProperty(name = "identity.security.swagger-enabled", havingValue = "true")
public class OpenApiConfiguration {
    private static final String BEARER = "bearerAuth";
    private static final String PROBLEM = "#/components/schemas/IdentityProblem";

    @Bean
    OpenAPI identityApi() {
        return new OpenAPI().info(new Info().title("AlergoAssist Identity API").version("1.0"))
                .components(new Components()
                        .addSecuritySchemes(BEARER, new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").bearerFormat("JWT"))
                        .addSchemas("IdentityProblem", new ObjectSchema()
                                .addProperty("type", new StringSchema().format("uri"))
                                .addProperty("title", new StringSchema())
                                .addProperty("status", new IntegerSchema())
                                .addProperty("detail", new StringSchema())
                                .addProperty("correlationId", new StringSchema().format("uuid"))));
    }

    @Bean
    OperationCustomizer identityResponses() {
        Set<Class<?>> controllers = Set.of(AuthController.class, AuthorizationController.class, UserController.class);
        return (operation, handler) -> {
            if (!controllers.contains(handler.getBeanType())) {
                return operation;
            }
            String method = handler.getMethod().getName();
            boolean auth = handler.getBeanType() == AuthController.class;
            boolean publicAccess = auth && Set.of("login", "refresh").contains(method);
            if (!publicAccess) {
                operation.addSecurityItem(new SecurityRequirement().addList(BEARER));
            }
            Map.of("400", "Invalid request", "401", "Authentication failed", "403", "Access denied",
                    "500", "Unexpected service error").forEach((status, description) ->
                        operation.getResponses().putIfAbsent(status, problem(description)));
            if (Set.of("user", "role", "update", "status", "roles", "verification", "appointmentVerification").contains(method)
                    && handler.getMethod().getParameterCount() > 0) {
                operation.getResponses().putIfAbsent("404", problem("Resource not found"));
            }
            if (Set.of("create", "update", "status", "roles").contains(method)
                    && handler.getBeanType() == UserController.class) {
                operation.getResponses().putIfAbsent("409", problem("Account conflict"));
            }
            if (auth && !"me".equals(method)) {
                operation.getResponses().putIfAbsent("429", problem("Authentication rate limit exceeded"));
            }
            return operation;
        };
    }

    private ApiResponse problem(String description) {
        return new ApiResponse().description(description).content(new Content()
                .addMediaType("application/problem+json", new MediaType().schema(new Schema<>().$ref(PROBLEM))));
    }
}
