package rw.smart.ecommerce.core.auth.service.impl;

import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;
import rw.smart.ecommerce.core.auth.dto.LoginRequest;
import rw.smart.ecommerce.core.auth.dto.RefreshRequest;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.core.auth.service.AuthService;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.security.audit.SecurityEventPublisher;
import rw.smart.ecommerce.security.audit.SecurityEventType;
import rw.smart.ecommerce.security.jwt.JwtProperties;
import rw.smart.ecommerce.security.jwt.JwtTokenProvider;
import rw.smart.ecommerce.security.jwt.TokenBlacklistService;
import rw.smart.ecommerce.security.jwt.TokenType;

/**
 * The token lifecycle, in one place.
 *
 * Authentication goes through the shared {@link AuthenticationManager} rather
 * than comparing hashes here. That is not ceremony: it means the password
 * encoder, the legacy-hash upgrade path and the account-disabled check are the
 * same ones every other authenticated request uses. A second implementation
 * would eventually disagree with the first, and the disagreement would be a
 * security hole rather than a bug.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider tokenProvider;
    private final TokenBlacklistService blacklist;
    private final JwtProperties jwtProperties;
    private final SecurityEventPublisher securityEvents;

    @Override
    public TokenResponse login(LoginRequest request, HttpServletRequest httpRequest) {
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.login(), request.password()));
        } catch (AuthenticationException failed) {
            // ProviderManager already published the failure event that the audit
            // listener records, so nothing is written here - doing so would
            // produce two rows for one attempt. Rethrown for the global handler,
            // which answers with a deliberately vague 401.
            log.debug("Failed sign-in for '{}': {}", request.login(), failed.getClass().getSimpleName());
            throw failed;
        }

        AppUserPrincipal principal = (AppUserPrincipal) authentication.getPrincipal();
        return issuePair(principal, httpRequest, SecurityEventType.TOKEN_ISSUED, "Signed in with a password");
    }

    /**
     * Renews an access token without asking for the password again.
     *
     * Three things are checked, and each rules out a distinct attack: the
     * signature and expiry (a forged or stale token), the {@code typ} claim (an
     * access token being replayed here to sidestep the fifteen-minute window),
     * and the revocation list (a token from a session that has since been logged
     * out).
     */
    @Override
    public TokenResponse refresh(RefreshRequest request, HttpServletRequest httpRequest) {
        Claims claims = tokenProvider.parse(request.refreshToken())
                .orElseThrow(() -> reject(httpRequest, null, "Refresh token failed signature or expiry validation"));

        if (!tokenProvider.isOfType(claims, TokenType.REFRESH)) {
            throw reject(httpRequest, claims.getSubject(),
                    "Presented an access token where a refresh token was required");
        }

        String tokenId = tokenProvider.tokenId(claims);
        if (blacklist.isRevoked(tokenId)) {
            throw reject(httpRequest, claims.getSubject(), "Refresh token " + tokenId + " has been revoked");
        }

        AppUserPrincipal principal = tokenProvider.toPrincipal(claims)
                .orElseThrow(() -> reject(httpRequest, claims.getSubject(), "Refresh token carried unusable claims"));

        // The old refresh token is retired as the new pair is minted. Without
        // this a refresh token is a bearer credential that stays valid for a week
        // no matter how often it is used, so a copy stolen once keeps working
        // alongside the legitimate one; rotating it means the two cannot both
        // survive, and a second use of the retired token is a detectable event.
        blacklist.revoke(tokenId, tokenProvider.expiresAt(claims));

        return issuePair(principal, httpRequest, SecurityEventType.TOKEN_REFRESHED, "Exchanged a refresh token");
    }

    @Override
    public void logout(String rawToken, HttpServletRequest httpRequest) {
        if (rawToken == null || rawToken.isBlank()) return;

        tokenProvider.parse(rawToken).ifPresent(claims -> {
            String tokenId = tokenProvider.tokenId(claims);
            blacklist.revoke(tokenId, tokenProvider.expiresAt(claims));

            securityEvents.record(SecurityEventType.TOKEN_REVOKED, claims.getSubject(), httpRequest,
                    "Signed out; token " + tokenId + " revoked for the remainder of its lifetime");
        });

        // A token that will not parse is silently accepted as "already logged
        // out". Signing out is not an operation a caller should be able to fail:
        // returning an error here would leave a client that has already discarded
        // its token unable to complete the flow.
    }

    @Override
    public TokenResponse issueForFederatedLogin(AppUserPrincipal principal, HttpServletRequest httpRequest) {
        return issuePair(principal, httpRequest, SecurityEventType.OAUTH2_LOGIN_SUCCESS,
                "Signed in through an external identity provider");
    }

    @Override
    public TokenResponse issueForVerifiedSession(AppUserPrincipal principal, HttpServletRequest httpRequest) {
        return issuePair(principal, httpRequest, SecurityEventType.TOKEN_ISSUED,
                "Issued to an authenticated browser session for API calls");
    }

    private TokenResponse issuePair(AppUserPrincipal principal, HttpServletRequest httpRequest,
                                    SecurityEventType eventType, String detail) {

        String accessToken = tokenProvider.issueAccessToken(principal);
        String refreshToken = tokenProvider.issueRefreshToken(principal);

        securityEvents.record(eventType, principal.getEmail(), httpRequest, detail);

        return TokenResponse.of(
                accessToken,
                refreshToken,
                jwtProperties.getAccessTokenTtl().toSeconds(),
                principal.getId(),
                principal.getEmail(),
                principal.getRole());
    }

    /**
     * Records the refusal and produces the exception to throw with it.
     *
     * Returning the exception rather than throwing it keeps the call sites
     * readable as {@code throw reject(...)}, which is also what tells the
     * compiler the path ends there.
     */
    private AuthenticationException reject(HttpServletRequest httpRequest, String principal, String detail) {
        securityEvents.record(SecurityEventType.TOKEN_REJECTED, principal, httpRequest, detail);
        return new BadCredentialsException("The supplied token is not valid.");
    }
}
