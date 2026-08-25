package rw.smart.ecommerce.core.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.core.auth.dto.LoginRequest;
import rw.smart.ecommerce.core.auth.dto.RefreshRequest;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.core.auth.service.AuthService;
import rw.smart.ecommerce.security.jwt.JwtProperties;
import rw.smart.ecommerce.utils.response.StandardResponse;

/**
 * The token endpoints.
 *
 * Login and refresh are open by necessity — obtaining a credential cannot itself
 * require one. Logout is not: revoking a token means knowing which token, so it
 * is authenticated like every other call.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Bearer token issue, renewal and revocation")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final JwtProperties jwtProperties;

    @Operation(summary = "Sign in and receive a token pair",
            description = """
                    Accepts an e-mail address or a username. Returns a short-lived access
                    token and a longer-lived refresh token; send the access token as
                    `Authorization: Bearer <token>` on subsequent calls.

                    A wrong password and an unknown account produce the same 401 with the
                    same message - telling them apart would turn this endpoint into an
                    account enumerator.""")
    @PostMapping("/login")
    public ResponseEntity<StandardResponse<TokenResponse>> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {

        TokenResponse tokens = authService.login(request, httpRequest);
        return ResponseEntity.ok(StandardResponse.ok("Signed in successfully", tokens));
    }

    @Operation(summary = "Exchange a refresh token for a new access token",
            description = """
                    The presented refresh token is retired in the same step. A refresh token
                    is a bearer credential valid for days, so leaving it usable after a
                    refresh would let a stolen copy keep working alongside the legitimate
                    one; rotating means only one of the two can survive.""")
    @PostMapping("/refresh")
    public ResponseEntity<StandardResponse<TokenResponse>> refresh(
            @Valid @RequestBody RefreshRequest request, HttpServletRequest httpRequest) {

        TokenResponse tokens = authService.refresh(request, httpRequest);
        return ResponseEntity.ok(StandardResponse.ok("Token refreshed successfully", tokens));
    }

    /**
     * The raw header is taken rather than the {@code Authentication}, because
     * revocation keys on the token's {@code jti} and the principal does not carry
     * it — only the token itself does.
     */
    @Operation(summary = "Sign out and revoke the presented token",
            description = """
                    The token is added to the in-memory revocation list for the remainder of
                    its lifetime. That list is per-instance: on a multi-replica deployment a
                    revoked token stays valid on a replica that never saw this call, until
                    it expires on its own. The access-token lifetime, not this endpoint, is
                    the real upper bound.""")
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/logout")
    public ResponseEntity<StandardResponse<Void>> logout(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            HttpServletRequest httpRequest) {

        authService.logout(stripScheme(authorizationHeader), httpRequest);
        return ResponseEntity.ok(StandardResponse.ok("Signed out successfully", null));
    }

    /**
     * Returns null for a Basic credential, which is correct: there is no token to
     * revoke, and signing out of a scheme that sends the password on every
     * request is not a thing the server can do.
     */
    private String stripScheme(String authorizationHeader) {
        String prefix = jwtProperties.getTokenPrefix();

        if (authorizationHeader == null || !authorizationHeader.startsWith(prefix)) return null;
        return authorizationHeader.substring(prefix.length()).trim();
    }
}
