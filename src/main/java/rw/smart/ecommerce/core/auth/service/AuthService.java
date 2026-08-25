package rw.smart.ecommerce.core.auth.service;

import jakarta.servlet.http.HttpServletRequest;
import rw.smart.ecommerce.core.auth.dto.LoginRequest;
import rw.smart.ecommerce.core.auth.dto.RefreshRequest;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;

/** Issues, renews and revokes bearer tokens. */
public interface AuthService {

    /**
     * Verifies a password and mints a token pair.
     *
     * @throws org.springframework.security.core.AuthenticationException when the
     *         credentials are wrong or the account is disabled. The global
     *         handler turns that into a deliberately vague 401 — naming which of
     *         the two failed would let the endpoint be used to enumerate
     *         accounts.
     */
    TokenResponse login(LoginRequest request, HttpServletRequest httpRequest);

    /** Exchanges a valid, unrevoked refresh token for a new access token. */
    TokenResponse refresh(RefreshRequest request, HttpServletRequest httpRequest);

    /**
     * Revokes the presented access token.
     *
     * @param rawToken the token as it arrived on the {@code Authorization}
     *                 header. It is needed in raw form because revocation keys on
     *                 the {@code jti}, and only parsing the token recovers it.
     */
    void logout(String rawToken, HttpServletRequest httpRequest);
}
