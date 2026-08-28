package rw.smart.ecommerce.security.ratelimit;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

/**
 * Binds {@code app.ratelimit.*}.
 *
 * Defaults are declared here rather than only in the properties file so the
 * limiter is safe with no configuration at all. A rate limiter that silently
 * does nothing when a key is missing is worse than none, because it is believed
 * in.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.ratelimit")
public class RateLimitProperties {

    /**
     * Master switch. Off in the test profile, where a suite that fires a hundred
     * requests through MockMvc in a second would otherwise rate-limit itself and
     * fail for a reason that has nothing to do with what it was testing.
     */
    private boolean enabled = true;

    /**
     * Whether {@code X-Forwarded-For} may name the client.
     *
     * Default false, and that default is the security-relevant part.
     * {@code X-Forwarded-For} is a header the client sets. Trusting it
     * unconditionally makes the limiter bypassable by adding one header with a
     * random value per request, which turns "5 login attempts a minute" into
     * "unlimited login attempts". Turn it on only when this application sits
     * behind a reverse proxy that overwrites the header — not merely appends to
     * it — and is the only thing that can reach the port.
     */
    private boolean trustForwardedFor = false;

    /**
     * How long a bucket survives with no traffic before the sweep discards it.
     *
     * Must be at least one refill period, or a client that paces itself exactly
     * at the limit would have its bucket dropped and recreated full between
     * requests, which is a limiter that does not limit.
     */
    private Duration idleBucketTtl = Duration.ofMinutes(10);

    /** How often the sweep runs. Off the request path on purpose. */
    private Duration sweepInterval = Duration.ofMinutes(5);

    /**
     * A ceiling on the number of distinct buckets held.
     *
     * The sweep bounds the map over time; this bounds it at any instant. Without
     * it, a source rotating addresses faster than the sweep interval grows the
     * map without limit — an attacker-controlled allocation rate, which is the
     * shape of a memory-exhaustion bug rather than a rate limiter. When the
     * ceiling is reached the filter fails <em>closed</em>: see
     * {@code RateLimitRegistry}.
     */
    private int maxTrackedClients = 100_000;

    /**
     * Per-tier limits, keyed by {@link RateLimitTier} name. Relaxed binding
     * means {@code app.ratelimit.tiers.public-read.capacity} finds
     * {@code PUBLIC_READ}.
     */
    private Map<RateLimitTier, TierLimit> tiers = defaults();

    /**
     * One tier's bucket shape.
     *
     * {@code capacity} is the burst a client may spend at once; {@code refill}
     * tokens arrive every {@code period}. Capacity equal to the refill amount
     * means the sustained rate and the burst are the same number, which is the
     * easiest thing to explain to whoever is being limited.
     */
    @Getter
    @Setter
    public static class TierLimit {

        private long capacity;
        private long refill;
        private Duration period = Duration.ofMinutes(1);

        /**
         * Greedy drips tokens continuously across the period; intervally
         * releases the whole batch at once when the period rolls over.
         *
         * The choice is not cosmetic. For a brute-force surface, greedy refill
         * hands an attacker one token every {@code period / refill} — a steady
         * drip they can ride indefinitely with no visible boundary. Intervally
         * gives a discrete window, which also makes {@code Retry-After} an
         * honest number rather than an estimate. For ordinary browsing greedy is
         * the kinder choice: a client that empties its bucket at second five
         * resumes at second six instead of stalling until the top of the minute.
         */
        private boolean greedy = true;

        static TierLimit of(long capacity, long refill, Duration period, boolean greedy) {
            TierLimit limit = new TierLimit();
            limit.capacity = capacity;
            limit.refill = refill;
            limit.period = period;
            limit.greedy = greedy;
            return limit;
        }
    }

    /**
     * The shipped defaults, with the reasoning for each number.
     *
     * All four are per source address per minute. Note that everyone behind one
     * corporate NAT or a mobile carrier's CGNAT shares a bucket — an unavoidable
     * consequence of enforcing before authentication, discussed in
     * {@code RateLimitFilter} — so these are set with the shared case in mind.
     */
    private static Map<RateLimitTier, TierLimit> defaults() {
        Duration minute = Duration.ofMinutes(1);
        Map<RateLimitTier, TierLimit> map = new EnumMap<>(RateLimitTier.class);

        // Sized against human behaviour: somebody who has forgotten their
        // password tries three or four times, not five a minute forever.
        // Intervally, so a patient attacker cannot ride a continuous drip.
        // Together with BCrypt and the fifteen-minute token TTL this puts an
        // online brute-force well under ten thousand attempts a day per address.
        map.put(RateLimitTier.AUTHENTICATION, TierLimit.of(5, 5, minute, false));

        // The generous tier. These reads are cached and cheap, and this is the
        // surface most likely to sit behind a shared address. A person browsing
        // does five to twenty requests a minute; a shared office address with
        // ten browsers still fits.
        map.put(RateLimitTier.PUBLIC_READ, TierLimit.of(100, 100, minute, true));

        // The lowest non-auth ceiling, because these are the most expensive
        // reads in the system - aggregates over the whole order history. They
        // are also admin-only and cached for five minutes, so an operator
        // refreshing a dashboard never approaches thirty.
        map.put(RateLimitTier.REPORTING, TierLimit.of(30, 30, minute, true));

        // Checkout and every other write. One per second sustained is far above
        // any real customer and far below what would trouble the pool.
        map.put(RateLimitTier.MUTATION, TierLimit.of(60, 60, minute, true));

        return map;
    }

    /**
     * Never null. A tier missing from configuration falls back to its shipped
     * default rather than to "unlimited" — the failure mode of a limiter should
     * not be silently switching itself off.
     */
    public TierLimit limitFor(RateLimitTier tier) {
        TierLimit configured = tiers.get(tier);
        return configured != null ? configured : defaults().get(tier);
    }
}
