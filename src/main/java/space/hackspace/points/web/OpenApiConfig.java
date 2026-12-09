package space.hackspace.points.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI description of /api/v1 (served at /api/v1/openapi.json, UI at /api/docs). */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI hackspacePointsOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Hackspace Points API").version("v1")
                        .description("""
                                Semi-regular hackspace chores whose points ramp up over time.
                                Authenticate with a bearer JWT from the hackspace's OIDC provider (Keycloak).
                                Within v1 fields are only ever added; breaking changes go to /api/v2."""))
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
