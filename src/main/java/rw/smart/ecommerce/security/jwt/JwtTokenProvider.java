package rw.smart.ecommerce.security.jwt;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.security.AppUserPrincipal;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues and verifies the application's JSON Web Tokens.
 *
 * Signed with HMAC-SHA256. A symmetric algorithm is the right choice here
 * because the same service both mints and verifies: an asymmetric key pair buys
 * the ability to let a third party verify without being able to sign, and
 * nothing in this system needs that.
 *
 * <h2>Claims</h2>
 * <pre>
 * sub   the e-mail address, i.e. the login identity
 * uid   the account id, so ownership checks need no database round trip
 * role  the single role name, without the ROLE_ prefix
 * typ   ACCESS or REFRESH
 * jti   a UUID, and the key the revocation list is built on
 * iss   app.jwt.issuer
 * iat / exp
 * </pre>
 *
 * {@code typ} is not decoration. A refresh token is deliberately long-lived; if
 * the filter could not tell the two apart, presenting one as an access token
 * would grant a week of access from a credential meant only to buy a new
 * fifteen-minute one.
 *
 * {@code jti} is what makes revocation possible at all. Blacklisting the token
 * string itself would mean holding signatures in memory — a second credential
 * store — whereas a UUID identifies the token without being usable as one.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtTokenProvider {

    static final String CLAIM_USER_ID = "uid";
    static final String CLAIM_ROLE = "role";
    static final String CLAIM_TOKEN_TYPE = "typ";

    private final JwtProperties properties;

    private SecretKey signingKey;

    /**
     * Resolved once at startup rather than per call, and validated here so a
     * misconfigured secret fails the context refresh instead of the first login
     * attempt of the day.
     */
    @PostConstruct
    void initialiseSigningKey() {
        String secret = properties.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "app.jwt.secret is not set. There is no default: a shared fallback secret would let "
                            + "anyone who has read this repository mint a token for any account.");
        }

        byte[] keyBytes = decode(secret);
        if (keyBytes.length < properties.getMinimumSecretBytes()) {
            throw new IllegalStateException(
                    "app.jwt.secret decodes to %d bytes; HMAC-SHA256 needs at least %d. A short key is "
                            .formatted(keyBytes.length, properties.getMinimumSecretBytes())
                            + "brute-forceable offline by anyone holding a single issued token.");
        }

        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        log.info("JWT signing key initialised; access tokens live for {}, refresh tokens for {}",
                properties.getAccessTokenTtl(), properties.getRefreshTokenTtl());
    }

    /**
     * Accepts Base64 and, as a fallback, raw text.
     *
     * The fallback exists because a developer setting a local secret will
     * reasonably type a passphrase rather than encode one, and failing that with
     * a decoder error explains nothing about what was wanted.
     */
    private byte[] decode(String secret) {
        try {
            return Decoders.BASE64.decode(secret);
        } catch (IllegalArgumentException notBase64) {
            return secret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    public String issueAccessToken(AppUserPrincipal principal) {
        return issue(principal, TokenType.ACCESS, properties.getAccessTokenTtl());
    }

    public String issueRefreshToken(AppUserPrincipal principal) {
        return issue(principal, TokenType.REFRESH, properties.getRefreshTokenTtl());
    }

    private String issue(AppUserPrincipal principal, TokenType type, java.time.Duration ttl) {
        Instant now = Instant.now();
        Instant expiry = now.plus(ttl);

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer(properties.getIssuer())
                .subject(principal.getEmail())
                .claim(CLAIM_USER_ID, principal.getId())
                .claim(CLAIM_ROLE, principal.getRole().name())
                .claim(CLAIM_TOKEN_TYPE, type.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey)
                .compact();
    }

    /**
     * Verifies signature, issuer and expiry, and returns the claims.
     *
     * Returns empty rather than throwing: an unparseable token is an ordinary
     * event on a public endpoint, not an exceptional one, and the filter has to
     * carry on regardless. The reason is logged at debug — logging it higher
     * turns a scan of the login endpoint into a flood of production warnings.
     */
    public Optional<Claims> parse(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(properties.getIssuer())
                    .clockSkewSeconds(properties.getClockSkew().toSeconds())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            return Optional.of(claims);
        } catch (JwtException | IllegalArgumentException rejected) {
            log.debug("Rejected a bearer token: {}", rejected.getMessage());
            return Optional.empty();
        }
    }

    /** True when the token is of the expected kind — see the class notes on {@code typ}. */
    public boolean isOfType(Claims claims, TokenType expected) {
        return expected.name().equals(claims.get(CLAIM_TOKEN_TYPE, String.class));
    }

    public String tokenId(Claims claims) {
        return claims.getId();
    }

    public Instant expiresAt(Claims claims) {
        return claims.getExpiration().toInstant();
    }

    /**
     * Rebuilds the principal from the claims alone.
     *
     * This is what keeps the filter free of a database call: the id, e-mail and
     * role were all written into the token at issue time, and the signature is
     * what makes them trustworthy. The cost is staleness — a role changed after
     * the token was minted is not reflected until it expires — which is the
     * trade every stateless scheme makes, and the reason the access token window
     * is fifteen minutes rather than a day.
     *
     * The password is null because a bearer token proves possession by itself
     * and there is nothing left to verify.
     */
    public Optional<AppUserPrincipal> toPrincipal(Claims claims) {
        try {
            Long userId = claims.get(CLAIM_USER_ID, Number.class).longValue();
            UserRole role = UserRole.valueOf(claims.get(CLAIM_ROLE, String.class));

            return Optional.of(new AppUserPrincipal(
                    userId,
                    claims.getSubject(),
                    null,
                    role,
                    // Provider and account status are not carried in the token:
                    // they are attributes of the account now, not of the moment
                    // it signed in, and a disabled account must lose access
                    // without waiting for a token to expire. The ABAC evaluator
                    // reads them from the database where they matter.
                    null,
                    true));
        } catch (IllegalArgumentException | NullPointerException malformed) {
            log.debug("Bearer token carried unusable claims: {}", malformed.toString());
            return Optional.empty();
        }
    }
}
