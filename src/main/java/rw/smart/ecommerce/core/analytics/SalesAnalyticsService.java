package rw.smart.ecommerce.core.analytics;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Live sales counters, held in heap and fed entirely by the async event
 * listeners.
 *
 * <h2>What this is for, and what it is not</h2>
 *
 * This is an <em>operational</em> view — "what has this instance sold since it
 * started" — answered without touching the database. The authoritative numbers
 * are the reporting aggregates in {@code ReportService}, which read the order
 * history and survive a restart. This one is cheap enough to update on every
 * order and cheap enough to read on every dashboard refresh, and it is
 * per-instance and lost on restart. Both statements are true at once; conflating
 * the two is how a counter ends up being treated as an accounting record.
 *
 * <h2>Why these structures</h2>
 *
 * <h4>{@link ConcurrentHashMap}, not a map behind a {@code ReadWriteLock}</h4>
 *
 * A {@code ReentrantReadWriteLock} around a plain {@code HashMap} was the
 * obvious alternative and is worse on both sides. Its readers still take a lock
 * and still write to a shared counter to do it, where {@code ConcurrentHashMap}
 * reads are genuinely lock-free; and every first-sale-of-a-product would
 * serialise behind one exclusive writer lock, where this map locks a single bin.
 * A read-write lock earns its place when the guarded structure has no concurrent
 * variant. This one does.
 *
 * {@code computeIfAbsent} rather than {@code get}-then-{@code putIfAbsent}: the
 * former is atomic and allocates nothing on the overwhelmingly common hit path,
 * the latter allocates an adder per call and throws it away.
 *
 * <h4>{@link LongAdder}, not {@code AtomicLong}</h4>
 *
 * These counters are written on every order and read only when somebody opens a
 * dashboard — write-heavy, read-rare, which is precisely the profile
 * {@code LongAdder} exists for. It spreads increments across per-thread cells
 * instead of contending on a single CAS'd word, so throughput stays flat as
 * threads are added. {@code AtomicLong} would put one contended cache line in
 * the path of every checkout. The trade is that {@code sum()} is O(cells) and
 * not an atomic snapshot — irrelevant here, because a dashboard reading a total
 * that is a few microseconds out of date is a dashboard reading a total.
 *
 * <h4>{@link AtomicInteger} for the low-stock gauge</h4>
 *
 * The exception that proves the rule above. This one is read about as often as
 * it is written and is often read as a condition rather than a display value, so
 * a single-word atomic beats striping and summing.
 *
 * <h4>Revenue is held in minor units as a {@code long}</h4>
 *
 * {@code BigDecimal} cannot be accumulated atomically: it is immutable, so the
 * only lock-free route is an {@code AtomicReference} with a compare-and-set
 * retry loop, which degenerates badly under exactly the contention this class is
 * built for. Cents in a {@code LongAdder} is exact — no binary floating point
 * anywhere — lock-free, and converts back on read, which happens rarely.
 *
 * <h2>What bounds the memory</h2>
 *
 * One entry per <em>distinct product sold since the last reset</em> — not per
 * order and not per request. That is bounded by the catalogue, which is the
 * honest answer to the question every in-memory structure in this project is
 * asked (compare {@code TokenBlacklistService}, sized by tokens revoked while
 * still valid).
 *
 * <h2>Why this is not under {@code service.impl}</h2>
 *
 * {@code ExecutionTimeAspect} advises {@code rw.smart.ecommerce.core..service.impl..*}
 * and writes a MongoDB document per invocation. Placing a counter increment
 * inside that pointcut would charge a document write to every order, which is
 * several orders of magnitude more expensive than the thing being measured.
 */
@Slf4j
@Service
public class SalesAnalyticsService {

    /** product id -> units sold. */
    private final Map<Long, LongAdder> unitsByProduct = new ConcurrentHashMap<>();

    /** product id -> gross revenue in minor units. */
    private final Map<Long, LongAdder> centsByProduct = new ConcurrentHashMap<>();

    private final LongAdder ordersPlaced = new LongAdder();
    private final LongAdder ordersCancelled = new LongAdder();
    private final LongAdder grossCents = new LongAdder();
    private final LongAdder cancelledCents = new LongAdder();

    /** Distinct products currently sitting at or below the reorder threshold. */
    private final AtomicInteger productsLowOnStock = new AtomicInteger();

    /** Written once at construction and once per reset; read on every snapshot. */
    private volatile Instant since = Instant.now();

    private final int topProductLimit;

    public SalesAnalyticsService(@Value("${app.analytics.top-product-limit:10}") int topProductLimit) {
        this.topProductLimit = topProductLimit;
    }

    /**
     * Records one committed order. Called from the analytics listener, so it runs
     * on an event thread and never on the request thread.
     */
    public void recordOrder(Long orderId, BigDecimal totalAmount, Map<Long, Integer> unitsPerProduct,
                            Map<Long, BigDecimal> revenuePerProduct) {

        ordersPlaced.increment();
        grossCents.add(toCents(totalAmount));

        unitsPerProduct.forEach((productId, units) ->
                unitsByProduct.computeIfAbsent(productId, id -> new LongAdder()).add(units));

        revenuePerProduct.forEach((productId, revenue) ->
                centsByProduct.computeIfAbsent(productId, id -> new LongAdder()).add(toCents(revenue)));

        log.debug("Analytics: order {} recorded across {} product(s)", orderId, unitsPerProduct.size());
    }

    /**
     * Records a cancellation as its own pair of counters rather than subtracting
     * from the gross ones.
     *
     * Netting it out in place would make the two numbers indistinguishable — a
     * quiet day and a busy day with a matching pile of cancellations would read
     * identically, and the second is the one worth noticing.
     */
    public void recordCancellation(Long orderId, BigDecimal refundedAmount) {
        ordersCancelled.increment();
        cancelledCents.add(toCents(refundedAmount));
        log.debug("Analytics: order {} cancellation recorded", orderId);
    }

    public void recordLowStock(Long productId) {
        int total = productsLowOnStock.incrementAndGet();
        log.debug("Analytics: product {} is low on stock ({} flagged since {})", productId, total, since);
    }

    /**
     * An immutable point-in-time read.
     *
     * Not an atomic snapshot across all the counters, and it does not need to be:
     * the counters are independent measures of a system that is still running, so
     * there is no consistent instant to capture even in principle. Pretending
     * otherwise would mean a global lock on the hot path to make a dashboard
     * marginally more self-consistent.
     */
    public SalesSnapshot snapshot() {
        return new SalesSnapshot(
                since,
                Instant.now(),
                ordersPlaced.sum(),
                ordersCancelled.sum(),
                fromCents(grossCents.sum()),
                fromCents(cancelledCents.sum()),
                fromCents(grossCents.sum() - cancelledCents.sum()),
                productsLowOnStock.get(),
                unitsByProduct.size(),
                topProducts());
    }

    /**
     * The busiest products, ranked.
     *
     * A plain serial stream over the entry set. The map holds at most one entry
     * per product sold, and sorting a few thousand entries serially is faster
     * than the fork, submit and merge a parallel stream would spend before doing
     * any work — quite apart from the parallel stream running on the shared
     * {@code ForkJoinPool.commonPool()}, which this application keeps clear for
     * reasons set out in {@code AsyncConfig}.
     */
    private Map<Long, Long> topProducts() {
        return unitsByProduct.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<Long, LongAdder> e) -> e.getValue().sum()).reversed())
                .limit(topProductLimit)
                .collect(LinkedHashMap::new,
                        (map, entry) -> map.put(entry.getKey(), entry.getValue().sum()),
                        LinkedHashMap::putAll);
    }

    /** Starts a fresh measurement window. Used by the benchmark harness. */
    public void reset() {
        unitsByProduct.clear();
        centsByProduct.clear();
        ordersPlaced.reset();
        ordersCancelled.reset();
        grossCents.reset();
        cancelledCents.reset();
        productsLowOnStock.set(0);
        since = Instant.now();
        log.info("Sales analytics counters reset");
    }

    /**
     * {@code RoundingMode.HALF_UP} is stated rather than left to the default,
     * which is {@code UNNECESSARY} and throws on any value carrying more than two
     * decimal places. Prices are two-decimal today; a percentage discount applied
     * later would produce a third, and the counter should not be the thing that
     * fails when it does.
     */
    private static long toCents(BigDecimal amount) {
        if (amount == null) return 0L;
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static BigDecimal fromCents(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }
}
