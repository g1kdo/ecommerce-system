package rw.smart.ecommerce.core.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * A read of {@link SalesAnalyticsService}'s counters.
 *
 * {@code since} and {@code takenAt} are both present so the numbers cannot be
 * read without their window. A bare "412 orders" invites the reader to assume a
 * period; "412 orders between these two instants" does not.
 */
public record SalesSnapshot(
        Instant since,
        Instant takenAt,
        long ordersPlaced,
        long ordersCancelled,
        BigDecimal grossRevenue,
        BigDecimal cancelledRevenue,
        BigDecimal netRevenue,
        int lowStockFlags,
        int distinctProductsSold,
        Map<Long, Long> topProductsByUnits) {
}
