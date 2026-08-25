package rw.smart.ecommerce.security.jwt;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.security.audit.SecurityEventPublisher;
import rw.smart.ecommerce.security.audit.SecurityEventType;

import java.io.IOException;

/**
 * Turns a {@code Authorization: Bearer …} header into an authenticated security
 * context.
 *
 * <h2>What it deliberately does not do</h2>
 *
 * It never rejects a request by itself. A missing, malformed, expired or revoked
 * token leaves the context empty and the chain continues — and the request is
 * then refused, or not, by the authorization rules further down. That matters
 * for three reasons: the catalogue endpoints are public and must serve an
 * anonymous caller carrying a stale token; HTTP Basic is still supported on the
 * same chain and gets its turn after this filter; and turning every bad token
 * into an immediate 401 here would bypass the entry point that gives the rest of
 * the API its consistent error shape.
 *
 * It also performs no database read. Everything the principal needs was signed
 * into the token, which is the point of a stateless scheme — see
 * {@link JwtTokenProvider#toPrincipal} for what that costs in staleness and why
 * the access-token window is short because of it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final TokenBlacklistService blacklist;
    private final JwtProperties properties;
    private final SecurityEventPublisher securityEvents;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {

        String token = extractBearerToken(request);

        // No token at all is the ordinary case for a public endpoint or a Basic
        // client. Nothing to record, nothing to do.
        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        // An already-authenticated context means something earlier in the chain
        // won. Overwriting it here would silently let a bearer token replace an
        // identity the container had already established.
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        tokenProvider.parse(token).ifPresentOrElse(
                claims -> authenticate(request, claims),
                () -> securityEvents.record(SecurityEventType.TOKEN_REJECTED, null, request,
                        "Signature, issuer or expiry check failed"));

        filterChain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, Claims claims) {
        // A refresh token is long-lived by design. Accepting one here would turn
        // a credential meant to buy a new fifteen-minute token into a week of
        // access.
        if (!tokenProvider.isOfType(claims, TokenType.ACCESS)) {
            securityEvents.record(SecurityEventType.TOKEN_REJECTED, claims.getSubject(), request,
                    "Presented a refresh token where an access token was required");
            return;
        }

        String tokenId = tokenProvider.tokenId(claims);
        if (blacklist.isRevoked(tokenId)) {
            securityEvents.record(SecurityEventType.TOKEN_REJECTED, claims.getSubject(), request,
                    "Token " + tokenId + " has been revoked");
            return;
        }

        tokenProvider.toPrincipal(claims).ifPresent(principal -> {
            UsernamePasswordAuthenticationToken authentication =
                    UsernamePasswordAuthenticationToken.authenticated(
                            principal, null, principal.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

            // A fresh context rather than mutating the existing one: since Spring
            // Security 6 the holder's strategy may share a deferred context
            // between threads, and setting the authentication in place is what
            // leaks one request's identity into another.
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);

            log.debug("Authenticated {} from bearer token {}", principal.getEmail(), tokenId);
        });
    }

    /**
     * Reads the header, tolerating a missing one and rejecting a wrong scheme.
     *
     * The prefix comparison is case-sensitive on purpose: {@code Bearer} is what
     * the specification defines, and quietly accepting {@code bearer} would hide
     * a client bug that some other server will not be so forgiving about.
     */
    private String extractBearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String prefix = properties.getTokenPrefix();

        if (header == null || !header.startsWith(prefix)) return null;

        String token = header.substring(prefix.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /**
     * The CSRF demonstration chain authenticates with a session cookie and has no
     * business reading bearer tokens. Skipping it there keeps the two surfaces
     * genuinely separate rather than nominally so.
     */
    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/v1/session/");
    }
}
