package rw.smart.ecommerce.core.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.core.analytics.SalesAnalyticsService;
import rw.smart.ecommerce.core.analytics.SalesSnapshot;
import rw.smart.ecommerce.security.ratelimit.RateLimitRegistry;
import rw.smart.ecommerce.security.ratelimit.RateLimitStats;
import rw.smart.ecommerce.utils.response.StandardResponse;

/**
 * The live counters, for operators and for the benchmark harness.
 *
 * Authorised the same way {@code ReportController} is — once on the class,
 * because every endpoint here aggregates across all customers and repeating the
 * annotation per method is what eventually leaves one of them public.
 *
 * Deliberately separate from {@code /api/v1/reports}: those numbers are read
 * from the order history and are authoritative, these are in-heap, per-instance
 * and lost on restart. Serving both under one path would invite a reader to
 * treat them as interchangeable.
 */
@RestController
@RequestMapping("/api/v1/analytics")
@PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
@Tag(name = "Analytics", description = "Live in-memory sales counters (admin only)")
@RequiredArgsConstructor
public class AnalyticsController {

    private final SalesAnalyticsService analytics;
    private final RateLimitRegistry rateLimits;

    @Operation(summary = "Live sales counters for this instance",
            description = "In-memory, per-instance and reset on restart. For authoritative figures "
                    + "use /api/v1/reports, which reads the order history.")
    @GetMapping
    public ResponseEntity<StandardResponse<SalesSnapshot>> snapshot() {
        SalesSnapshot snapshot = analytics.snapshot();
        return ResponseEntity.ok(StandardResponse.ok(
                "Counters since " + snapshot.since(), snapshot));
    }

    /**
     * Starts a fresh measurement window.
     *
     * A {@code DELETE} rather than a {@code POST /reset}: the operation clears a
     * resource rather than creating one, and expressing it as a verb in the path
     * is how a REST surface accumulates them.
     */
    /**
     * The limiter's own counters.
     *
     * Here rather than on the actuator because the interesting number —
     * {@code trackedClients} approaching {@code maxTrackedClients} — is an
     * operational signal that wants the same authorisation as the rest of this
     * controller, and because it must not be reachable by whatever is being
     * limited.
     */
    @Operation(summary = "Rate limiter counters",
            description = "Permitted and rejected requests per tier, plus how close the bucket "
                    + "registry is to its ceiling. Per-instance, like the limiter itself.")
    @GetMapping("/rate-limits")
    public ResponseEntity<StandardResponse<RateLimitStats>> rateLimits() {
        RateLimitStats stats = rateLimits.stats();
        return ResponseEntity.ok(StandardResponse.ok(
                stats.trackedClients() + " client bucket(s) tracked", stats));
    }

    @Operation(summary = "Reset the counters and start a new window",
            description = "Used between benchmark runs so a measurement is not polluted by warm-up traffic.")
    @DeleteMapping
    public ResponseEntity<StandardResponse<SalesSnapshot>> reset() {
        SalesSnapshot finalReading = analytics.snapshot();
        analytics.reset();
        // The limiter's counters are reset with them: a benchmark that reports
        // throughput without reporting how many requests were refused during the
        // same window is reporting half the result.
        rateLimits.clear();
        return ResponseEntity.ok(StandardResponse.ok(
                "Counters reset; the returned snapshot is the window that just ended", finalReading));
    }
}
