package rw.smart.ecommerce.security.jwt;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Binds the {@code app.jwt.*} keys from the active profile. */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

    /**
     * The HMAC signing key, Base64-encoded.
     *
     * There is deliberately no default. A signing secret with a fallback value is
     * a secret every deployment of this project shares, which means anyone who
     * has read the repository can mint a token claiming to be any user — the
     * same reasoning that removed the seeded admin password in Phase 3. Dev and
     * test declare their own throwaway value; prod reads it from the environment
     * and fails to start without it.
     */
    private String secret;

    /**
     * Rejected outright if a decoded secret is shorter than this. HMAC-SHA256 is
     * only as strong as its key, and a short one is brute-forceable offline by
     * anyone holding a single issued token.
     */
    private int minimumSecretBytes = 32;

    /** Written to, and checked against, the {@code iss} claim. */
    private String issuer = "smart-ecommerce";

    /**
     * Short by design. Revocation is per-instance and in-memory, so this window
     * is the real upper bound on how long a compromised token stays useful on a
     * replica that never saw the logout.
     */
    private Duration accessTokenTtl = Duration.ofMinutes(15);

    /** Long enough that a customer is not signed out mid-session. */
    private Duration refreshTokenTtl = Duration.ofDays(7);

    /**
     * Tolerance for clock drift between whatever issued a token and whatever
     * validates it. Without it, a server a few seconds behind rejects tokens it
     * has only just minted.
     */
    private Duration clockSkew = Duration.ofSeconds(30);

    /** The scheme expected on the {@code Authorization} header. */
    private String tokenPrefix = "Bearer ";

    // How often the revocation list drops entries that have expired anyway is
    // deliberately not bound here. @Scheduled resolves its interval from the
    // environment before any bean is available to read it from, so the value has
    // exactly one home: app.jwt.blacklist-sweep-interval in the properties file.
    // Declaring it in both places is how the two quietly diverge.
}
