package rw.smart.ecommerce.security.ratelimit;

import java.util.Map;

/**
 * A read of the limiter's counters.
 *
 * {@code trackedClients} against {@code maxTrackedClients} is the number worth
 * watching: the two converging means either genuine growth in distinct callers
 * or an address-rotating source, and {@code refusedForCapacity} above zero says
 * the ceiling has already been hit and requests are being failed closed.
 */
public record RateLimitStats(
        int trackedClients,
        int maxTrackedClients,
        long refusedForCapacity,
        Map<String, Long> permittedByTier,
        Map<String, Long> rejectedByTier) {
}
