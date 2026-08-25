package rw.smart.ecommerce.security.jwt;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Revocation for tokens that have not yet expired.
 *
 * <h2>The structure, and why it is this one</h2>
 *
 * A {@link ConcurrentHashMap} keyed by the token's {@code jti}. Both operations
 * that matter are O(1) on a hash lookup, and one of them —
 * {@link #isRevoked(String)} — runs on <em>every</em> authenticated request, so
 * anything with a scan in it would be paid for on the hot path. A sorted
 * structure would give ordered expiry at the cost of making that lookup
 * logarithmic, which is the wrong trade when sweeping happens once every ten
 * minutes and lookups happen thousands of times a second.
 *
 * The concurrent variant rather than a synchronized {@code HashMap}: reads are
 * lock-free and the write path locks a single bin, whereas a synchronized map
 * would serialise every authenticated request in the application behind one
 * monitor.
 *
 * The value stored is the token's original expiry. It is not needed to answer
 * the question — presence in the map is the answer — it is what makes the map
 * <em>bounded</em>. Without it there is no way to know when an entry stops
 * mattering, and a structure that only ever grows is a memory leak with a
 * respectable name. The same reasoning is why this project uses Caffeine rather
 * than the default {@code ConcurrentHashMap}-backed cache manager.
 *
 * So the map is sized by <em>tokens revoked while still valid</em> — not by
 * tokens ever issued, and not by users.
 *
 * <h2>The limitation, stated plainly</h2>
 *
 * This is per-instance. A token revoked on one replica stays valid on another
 * until it expires by itself. That is why {@code app.jwt.access-token-ttl} is
 * fifteen minutes: the TTL, not the blacklist, is the real upper bound on how
 * long a compromised token is useful. Cluster-wide revocation needs shared
 * state — Redis, or a revocation column read per request — and neither is in
 * this project's dependency set.
 */
@Slf4j
@Service
public class TokenBlacklistService {

    /** jti -> the expiry the token was minted with. */
    private final Map<String, Instant> revoked = new ConcurrentHashMap<>();

    /**
     * Marks a token as no longer acceptable.
     *
     * A token that has already expired is not recorded: it is rejected by
     * signature validation anyway, so storing it would add an entry that can
     * never change an outcome.
     */
    public void revoke(String tokenId, Instant expiresAt) {
        if (tokenId == null || expiresAt == null) return;
        if (expiresAt.isBefore(Instant.now())) return;

        revoked.put(tokenId, expiresAt);
        log.debug("Revoked token {}; {} entries held", tokenId, revoked.size());
    }

    /** O(1). Called for every request that carries a bearer token. */
    public boolean isRevoked(String tokenId) {
        return tokenId != null && revoked.containsKey(tokenId);
    }

    /** Exposed for the actuator-style visibility a test and the audit log want. */
    public int size() {
        return revoked.size();
    }

    /**
     * Drops entries whose tokens have expired on their own.
     *
     * Sweeping on a timer rather than on write keeps the cost off the request
     * path, and the interval is generous because a stale entry is harmless — it
     * refuses a token that would have been refused anyway. Only the memory it
     * occupies is worth reclaiming.
     */
    @Scheduled(fixedDelayString = "${app.jwt.blacklist-sweep-interval}")
    void sweepExpiredEntries() {
        Instant now = Instant.now();
        int before = revoked.size();

        revoked.values().removeIf(expiry -> expiry.isBefore(now));

        int removed = before - revoked.size();
        if (removed > 0) {
            log.debug("Swept {} expired revocation entries; {} remain", removed, revoked.size());
        }
    }

    /** Only for tests that need a known starting state. */
    void clear() {
        revoked.clear();
    }
}
