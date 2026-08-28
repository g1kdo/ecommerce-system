package rw.smart.ecommerce.security.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * The token buckets, one per (client, tier), and the counters over them.
 *
 * <h2>The structure, and why it is this one</h2>
 *
 * A {@link ConcurrentHashMap} keyed by {@code "<tier>|<client>"}. The lookup
 * runs on <em>every</em> request that is not exempt, so it has to be O(1) and it
 * has to not serialise — the same reasoning that shaped
 * {@code TokenBlacklistService}, and the same conclusion.
 *
 * {@code computeIfAbsent} rather than {@code containsKey} followed by
 * {@code put}: the pair is not atomic, and two threads racing on a client's
 * first request would each build a bucket and one would overwrite the other,
 * silently handing that client a fresh full bucket. {@code computeIfAbsent}
 * locks one bin and returns one bucket.
 *
 * A {@code ReentrantReadWriteLock} around a plain {@code HashMap} was the
 * alternative and is worse in both directions: readers would take a lock they do
 * not need, and every first-request-from-a-new-address would serialise behind
 * one exclusive writer. A read-write lock is for structures with no concurrent
 * variant.
 *
 * Bucket4j's {@code LocalBucket} is itself thread-safe and lock-free by default
 * ({@code SynchronizationStrategy.LOCK_FREE}, a CAS loop over an immutable
 * state), so no lock is held across a consumption either.
 *
 * <h2>What bounds the memory</h2>
 *
 * One entry per distinct <em>(source address, tier)</em> seen recently — and
 * "recently" is doing real work, because an unbounded version of this map is a
 * memory-exhaustion bug with an attacker-controlled growth rate: rotating source
 * addresses is free.
 *
 * Two bounds, because one is not enough. The scheduled sweep bounds the map
 * <em>over time</em>, discarding buckets idle longer than the configured TTL;
 * the {@code maxTrackedClients} ceiling bounds it <em>at any instant</em>, for
 * the case where addresses arrive faster than the sweep runs. On hitting the
 * ceiling the registry fails <b>closed</b> — it refuses the request rather than
 * waving it through. A limiter that stops limiting exactly when it is under
 * attack is not a limiter.
 *
 * Sweeping on a timer rather than on write keeps the eviction cost off the
 * request path, and a stale bucket is harmless in the meantime: it grants tokens
 * nobody is asking for.
 *
 * <h2>Counters: {@link LongAdder}, not {@code AtomicLong}</h2>
 *
 * Incremented on every request and read only when somebody scrapes the metrics
 * endpoint. {@code LongAdder} spreads those increments over per-thread cells
 * instead of contending on one CAS'd word; {@code AtomicLong} would place a
 * single contended cache line in the hottest path in the application. The cost
 * is that {@code sum()} is not an atomic snapshot, which does not matter for a
 * counter nobody reconciles.
 *
 * The counter map itself is an {@link EnumMap} populated once in the constructor
 * and then wrapped unmodifiable. Its <em>structure</em> never changes after
 * publication, so it needs no concurrency control; only the {@code LongAdder}s
 * inside it mutate, and those are thread-safe by themselves.
 *
 * <h2>The limitation, stated plainly</h2>
 *
 * Per-instance. Behind three replicas a client gets three times the configured
 * allowance, because each holds its own map. That is a real weakening and it is
 * why the auth tier is set as low as it is. Cluster-wide enforcement needs
 * shared state — Bucket4j has Redis and Hazelcast back-ends for exactly this —
 * and neither is in this project's dependency set.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitRegistry {

    private final RateLimitProperties properties;

    /** "<tier>|<client>" -> that client's bucket for that tier. */
    private final Map<String, Entry> buckets = new ConcurrentHashMap<>();

    private final Map<RateLimitTier, LongAdder> permitted = counters();
    private final Map<RateLimitTier, LongAdder> rejected = counters();

    /** Requests refused because the registry was already at its ceiling. */
    private final LongAdder refusedForCapacity = new LongAdder();

    /**
     * Attempts to spend one token.
     *
     * Returns the probe rather than a boolean so the caller can build the
     * {@code Retry-After} and {@code X-RateLimit-Remaining} headers from the same
     * consumption it just performed. Asking the bucket a second question would
     * report a state that has already moved on.
     */
    public ConsumptionProbe tryConsume(RateLimitTier tier, String clientKey) {
        Entry entry = resolve(tier, clientKey);

        if (entry == null) {
            refusedForCapacity.increment();
            rejected.get(tier).increment();
            // Fail closed. See the class notes: the alternative is a limiter
            // that switches itself off under precisely the load it exists for.
            return ConsumptionProbe.rejected(0, 0, properties.getIdleBucketTtl().toNanos());
        }

        entry.touch();
        ConsumptionProbe probe = entry.bucket().tryConsumeAndReturnRemaining(1);

        if (probe.isConsumed()) {
            permitted.get(tier).increment();
        } else {
            rejected.get(tier).increment();
        }
        return probe;
    }

    /**
     * Returns null once the ceiling is reached rather than creating an entry.
     *
     * The size check is deliberately outside {@code computeIfAbsent}: calling
     * {@code size()} from inside a mapping function is a re-entrant operation on
     * the same map, which {@code ConcurrentHashMap} documents as capable of
     * deadlocking. The consequence is that the ceiling is approximate under a
     * burst of new clients — a handful of entries may slip past it. That is the
     * right trade: an approximate bound that cannot deadlock beats an exact one
     * that can.
     */
    private Entry resolve(RateLimitTier tier, String clientKey) {
        String key = tier.name() + '|' + clientKey;

        Entry existing = buckets.get(key);
        if (existing != null) return existing;

        if (buckets.size() >= properties.getMaxTrackedClients()) {
            log.warn("Rate-limit registry is at its ceiling of {} entries; refusing new client {}",
                    properties.getMaxTrackedClients(), clientKey);
            return null;
        }

        return buckets.computeIfAbsent(key, k -> new Entry(newBucket(tier)));
    }

    /**
     * One bandwidth per bucket. Bucket4j supports several on one bucket — a
     * short burst limit alongside a long sustained one — and that is deliberately
     * not used here: two limits mean two numbers to explain in a 429 and two
     * places for the {@code Retry-After} to come from, for a surface where the
     * burst and the sustained rate are intentionally the same number.
     */
    private Bucket newBucket(RateLimitTier tier) {
        RateLimitProperties.TierLimit limit = properties.limitFor(tier);
        Duration period = limit.getPeriod();

        Bandwidth bandwidth = limit.isGreedy()
                ? Bandwidth.builder().capacity(limit.getCapacity())
                        .refillGreedy(limit.getRefill(), period).build()
                : Bandwidth.builder().capacity(limit.getCapacity())
                        .refillIntervally(limit.getRefill(), period).build();

        return Bucket.builder().addLimit(bandwidth).build();
    }

    /**
     * Drops buckets nobody has used for longer than the TTL.
     *
     * {@code removeIf} on the entry set is atomic per bin and safe against
     * concurrent traffic; a bucket removed a microsecond before its owner's next
     * request is simply recreated, and recreated <em>full</em> — which is why the
     * TTL must be at least one refill period. A shorter TTL would let a client
     * pacing itself just under the limit reset its own bucket between requests.
     */
    @Scheduled(fixedDelayString = "${app.ratelimit.sweep-interval:5m}")
    void sweepIdleBuckets() {
        long cutoff = System.nanoTime() - properties.getIdleBucketTtl().toNanos();
        int before = buckets.size();

        buckets.values().removeIf(entry -> entry.lastSeenNanos() < cutoff);

        int removed = before - buckets.size();
        if (removed > 0) {
            log.debug("Swept {} idle rate-limit bucket(s); {} remain", removed, buckets.size());
        }
    }

    /** For the metrics endpoint and for the benchmark harness. */
    public RateLimitStats stats() {
        Map<String, Long> permittedByTier = new java.util.LinkedHashMap<>();
        Map<String, Long> rejectedByTier = new java.util.LinkedHashMap<>();

        for (RateLimitTier tier : RateLimitTier.values()) {
            permittedByTier.put(tier.name(), permitted.get(tier).sum());
            rejectedByTier.put(tier.name(), rejected.get(tier).sum());
        }

        return new RateLimitStats(
                buckets.size(),
                properties.getMaxTrackedClients(),
                refusedForCapacity.sum(),
                permittedByTier,
                rejectedByTier);
    }

    /** Only for tests and benchmark runs that need a known starting state. */
    public void clear() {
        buckets.clear();
        permitted.values().forEach(LongAdder::reset);
        rejected.values().forEach(LongAdder::reset);
        refusedForCapacity.reset();
    }

    private static Map<RateLimitTier, LongAdder> counters() {
        Map<RateLimitTier, LongAdder> map = new EnumMap<>(RateLimitTier.class);
        for (RateLimitTier tier : RateLimitTier.values()) {
            map.put(tier, new LongAdder());
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * A bucket plus the last time it was touched.
     *
     * {@code System.nanoTime} rather than {@code currentTimeMillis} because this
     * is a duration measurement and only the former is monotonic — a wall clock
     * stepped backwards by NTP would make every bucket look freshly used, or
     * every bucket look idle, depending on direction.
     *
     * The timestamp is an {@link AtomicLong} rather than a plain {@code long}
     * so the write is not torn on a 32-bit JVM and is visible to the sweep
     * thread. It is <em>not</em> a {@code LongAdder}: this is a set-to-latest,
     * not an accumulate, and reads happen on every sweep pass.
     */
    private record Entry(Bucket bucket, AtomicLong lastSeen) {

        Entry(Bucket bucket) {
            this(bucket, new AtomicLong(System.nanoTime()));
        }

        void touch() {
            lastSeen.lazySet(System.nanoTime());
        }

        long lastSeenNanos() {
            return lastSeen.get();
        }
    }
}
