package rw.smart.ecommerce.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Document-level OpenAPI metadata. The per-endpoint descriptions live on the
 * controllers as {@code @Operation}, next to the code they describe, where they
 * are far more likely to be kept honest.
 *
 * Declaring the schemes here is what puts a working "Authorize" button in
 * Swagger UI — otherwise every secured endpoint reads as a 401 that the reader
 * has no way to get past.
 *
 * Both schemes are declared because both work on every endpoint, and each suits
 * a different reader: Basic is one dialog and no setup, while the bearer scheme
 * is what a real client uses and is the only way to exercise the token
 * endpoints. Listing them as two security items rather than one means either
 * satisfies a request, which is exactly how the filter chain behaves.
 */
@Configuration
public class OpenApiConfig {

    private static final String BASIC_AUTH = "basicAuth";
    private static final String BEARER_AUTH = "bearerAuth";

    @Bean
    public OpenAPI ecommerceOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Smart E-Commerce System API")
                        .version("v1")
                        .description("""
                                REST and GraphQL API for the Smart E-Commerce System.

                                Catalogue reads are public. Everything else is authorised by role
                                and, where a resource belongs to somebody, by ownership as well —
                                an endpoint marked *(Admin and staff)* still refuses a staff member
                                reading a customer's order unless they have operational duty over
                                it. Enforcement is @PreAuthorize on the entry point; see the
                                Security section of the README for the full matrix.

                                Sign in at POST /api/v1/auth/login for a bearer token, or use HTTP
                                Basic — both are accepted everywhere.""")
                        .contact(new Contact().name("Smart E-Commerce Team")))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("""
                                                Paste the accessToken from POST /api/v1/auth/login — the \
                                                value only, Swagger adds the "Bearer " prefix itself.

                                                Access tokens last 15 minutes. When one expires, call \
                                                /api/v1/auth/refresh rather than signing in again.""")
                        )
                        .addSecuritySchemes(BASIC_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("basic")
                                        .description("""
                                                Use the Authorize button, not the browser's own popup.
                                                Username field: your account e-mail address or your username \
                                                (either works). The seeded administrator account and its
                                                password are printed once in the application log at first
                                                startup; they are deliberately not published here, because
                                                anything written into this document is a credential every
                                                deployment shares.""")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
                .addSecurityItem(new SecurityRequirement().addList(BASIC_AUTH));
    }
}
