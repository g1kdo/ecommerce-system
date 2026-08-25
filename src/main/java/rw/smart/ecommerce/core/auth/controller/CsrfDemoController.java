package rw.smart.ecommerce.core.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.util.Map;

/**
 * The session-backed, CSRF-protected counterpart to the stateless API.
 *
 * Nothing else in the application routes through here. It exists so the claim
 * made in {@code SecurityConfig} — that CSRF protection matters exactly where a
 * browser supplies the credential by itself, and nowhere else — can be executed
 * rather than only read.
 *
 * <pre>
 * 1. GET  /api/v1/session/csrf            -> token in the body, and in an XSRF-TOKEN cookie
 * 2. POST /api/v1/session/login           -> form-encoded username/password, needs the token
 * 3. POST /api/v1/session/whoami          -> succeeds only with the token; 403 without it
 * 4. POST /api/v1/session/logout          -> drops the session and both cookies
 * </pre>
 *
 * Step 3 is the demonstration. The session cookie alone is not enough, which is
 * precisely the attack a forged cross-site form would otherwise have carried out.
 */
@RestController
@RequestMapping("/api/v1/session")
@Tag(name = "Session (CSRF demo)",
        description = "Cookie-authenticated demonstration surface. The rest of the API is stateless and token-authenticated.")
@RequiredArgsConstructor
public class CsrfDemoController {

    /**
     * Hands out the CSRF token and, as a side effect, plants the cookie.
     *
     * The side effect is the reason this endpoint exists at all. Since Spring
     * Security 6 the token is resolved lazily — the repository is only consulted
     * if something actually asks for the value — so a client that never calls
     * this would receive no cookie and could never satisfy the check. Calling
     * {@link CsrfToken#getToken()} here is what forces it into existence.
     */
    @Operation(summary = "Fetch a CSRF token",
            description = """
                    Call this first. The token is returned in the body and set as a
                    readable `XSRF-TOKEN` cookie; send it back as the `X-XSRF-TOKEN`
                    header on every subsequent POST to this controller.""")
    @GetMapping("/csrf")
    public ResponseEntity<StandardResponse<Map<String, String>>> csrf(CsrfToken token) {
        Map<String, String> payload = Map.of(
                "headerName", token.getHeaderName(),
                "parameterName", token.getParameterName(),
                "token", token.getToken());

        return ResponseEntity.ok(StandardResponse.ok("CSRF token issued", payload));
    }

    /**
     * A state-changing POST behind the session cookie.
     *
     * Omit the {@code X-XSRF-TOKEN} header and this returns 403 even with a valid
     * session — which is the entire point of the endpoint.
     */
    @Operation(summary = "Confirm the session identity",
            description = """
                    Requires both the session cookie and a matching CSRF token.
                    Dropping the token header reproduces the rejection a forged
                    cross-site request would receive.""")
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/whoami")
    public ResponseEntity<StandardResponse<Map<String, String>>> whoami(Authentication authentication) {
        Map<String, String> payload = Map.of(
                "principal", authentication.getName(),
                "authorities", authentication.getAuthorities().toString());

        return ResponseEntity.ok(StandardResponse.ok("Session verified", payload));
    }
}
