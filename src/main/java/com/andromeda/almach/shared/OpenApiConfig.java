package com.andromeda.almach.shared;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    private static final Set<String> PUBLIC = Set.of("/api/v1/public/branding", "/api/v1/auth/register",
            "/api/v1/auth/login", "/api/v1/auth/select-account", "/api/v1/auth/refresh", "/api/v1/auth/forgot-password", "/api/v1/auth/reset-password",
            "/api/v1/auth/verify-email", "/api/v1/auth/resend-verification", "/api/v1/invitations/accept",
            "/api/v1/billing/webhook");
    private static final Set<String> ACCOUNT = Set.of("/api/v1/auth/logout", "/api/v1/workspaces", "/api/v1/workspaces/{id}",
            "/api/v1/billing", "/api/v1/billing/checkout", "/api/v1/billing/portal", "/api/v1/billing/plan", "/api/v1/billing/refresh");

    @Bean
    OpenAPI hourTechApi() {
        return new OpenAPI().info(new Info().title("HourTech API").version("1.0.0")
                        .description("Valores monetários decimais são serializados como strings. IDs de domínio são UUID v7."))
                .servers(List.of(new Server().url("/").description("Origem da API")))
                .components(new Components()
                        .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                        .addSecuritySchemes("platformGrant", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER).name("X-Almach-Platform-Grant")));
    }

    @Bean
    OpenApiCustomizer scopedOperations() {
        return api -> api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
            if (PUBLIC.contains(path)) return;
            var security = new SecurityRequirement().addList("bearerAuth");
            if (path.startsWith("/api/v1/platform/")) {
                if (!path.equals("/api/v1/platform/unlock")) security.addList("platformGrant");
            } else if (!ACCOUNT.contains(path)) {
                operation.addParametersItem(new HeaderParameter().name("X-Workspace-Id").required(false)
                        .description("Workspace da operação. A API valida o vínculo ativo; sem o cabeçalho, seleciona a empresa padrão autorizada.")
                        .schema(new StringSchema().format("uuid")));
            }
            operation.setSecurity(List.of(security));
        }));
    }
}
