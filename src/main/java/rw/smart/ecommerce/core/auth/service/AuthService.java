package rw.smart.ecommerce.core.auth.service;

import jakarta.servlet.http.HttpServletRequest;
import rw.smart.ecommerce.core.auth.dto.LoginRequest;
import rw.smart.ecommerce.core.auth.dto.RefreshRequest;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.security.AppUserPrincipal;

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

    /**
     * Mints a token pair for a caller whose identity has already been
     * established by something other than a password — the Google handshake.
     *
     * It exists so the OAuth2 success handler does not assemble tokens of its
     * own. Two places building token pairs is two places to keep the TTLs, the
     * claim structure and the audit record consistent, and they would not stay
     * that way.
     */
    TokenResponse issueForFederatedLogin(AppUserPrincipal principal, HttpServletRequest httpRequest);

    /**
     * Mints a token pair for a browser session that has already authenticated —
     * and, where the policy requires one, already presented its second factor.
     *
     * This exists because the two surfaces cannot share a credential. The API
     * chain is stateless, which means Spring Security installs a
     * {@code NullSecurityContextRepository} there and never looks at the session:
     * a page that sent only its cookie would be refused by every endpoint it
     * offered.
     *
     * Teaching that chain to read the session would be the shorter fix and the
     * wrong one. It has CSRF disabled precisely because it carries no ambient
     * credential, and accepting a cookie would let any origin drive a signed-in
     * user's browser against it. Handing the page a bearer token keeps the
     * ambient credential out of the API entirely.
     *
     * The token carries the caller's own role, so it is not a privilege upgrade —
     * every rule that refuses them through the session refuses them through this.
     */
    TokenResponse issueForVerifiedSession(AppUserPrincipal principal, HttpServletRequest httpRequest);
}
