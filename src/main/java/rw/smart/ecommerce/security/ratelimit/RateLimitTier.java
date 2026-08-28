package rw.smart.ecommerce.security.ratelimit;

/**
 * The rate-limit classes a request can fall into.
 *
 * Deliberately a bare enum: no capacity field, no refill rate, no constructor.
 * Those numbers are operational settings that differ per environment — a load
 * test wants them raised, production wants them lowered after an incident — and
 * a constant compiled into an enum is the one thing an operator cannot change.
 * They live in {@code app.ratelimit.tiers.*} instead, keyed by these names, and
 * the path-to-tier mapping lives in {@code RateLimitFilter} where it can be read
 * next to the paths it matches.
 */
public enum RateLimitTier {
    AUTHENTICATION,
    PUBLIC_READ,
    REPORTING,
    MUTATION
}
