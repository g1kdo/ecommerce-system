package rw.smart.ecommerce.core.analytics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The counters, under the concurrency they are actually written under.
 *
 * A single-threaded test of a {@code LongAdder} proves nothing that a
 * {@code long} would not also pass. The interesting cases here are the ones a
 * non-thread-safe implementation would fail: lost increments under contention,
 * and two threads racing to create the first adder for a product.
 */
@DisplayName("Live sales counters")
class SalesAnalyticsServiceTest {

    private SalesAnalyticsService analytics;

    @BeforeEach
    void setUp() {
        analytics = new SalesAnalyticsService(10);
    }

    @Test
    @DisplayName("revenue is exact, not approximate — cents are accumulated as longs")
    void revenueIsExact() {
        // Three values that lose precision the moment anything here touches a
        // double: 0.1 + 0.2 + 0.3 is 0.6000000000000001 in binary floating point.
        analytics.recordOrder(1L, new BigDecimal("0.10"), Map.of(), Map.of());
        analytics.recordOrder(2L, new BigDecimal("0.20"), Map.of(), Map.of());
        analytics.recordOrder(3L, new BigDecimal("0.30"), Map.of(), Map.of());

        assertEquals(0, new BigDecimal("0.60").compareTo(analytics.snapshot().grossRevenue()));
    }

    @Test
    @DisplayName("cancellations are counted separately, not netted out of the gross")
    void cancellationsAreCountedSeparately() {
        analytics.recordOrder(1L, new BigDecimal("100.00"), Map.of(), Map.of());
        analytics.recordOrder(2L, new BigDecimal("100.00"), Map.of(), Map.of());
        analytics.recordCancellation(2L, new BigDecimal("100.00"));

        SalesSnapshot snapshot = analytics.snapshot();

        // A quiet day and a busy day with a matching pile of cancellations must
        // not read identically. Gross stays at 200; net is what fell to 100.
        assertEquals(2, snapshot.ordersPlaced());
        assertEquals(1, snapshot.ordersCancelled());
        assertEquals(0, new BigDecimal("200.00").compareTo(snapshot.grossRevenue()));
        assertEquals(0, new BigDecimal("100.00").compareTo(snapshot.cancelledRevenue()));
        assertEquals(0, new BigDecimal("100.00").compareTo(snapshot.netRevenue()));
    }

    @Test
    @DisplayName("products are ranked by units sold and the list is capped")
    void topProductsAreRankedAndCapped() {
        SalesAnalyticsService capped = new SalesAnalyticsService(2);

        capped.recordOrder(1L, new BigDecimal("10.00"), Map.of(100L, 1), Map.of(100L, new BigDecimal("10.00")));
        capped.recordOrder(2L, new BigDecimal("30.00"), Map.of(200L, 3), Map.of(200L, new BigDecimal("30.00")));
        capped.recordOrder(3L, new BigDecimal("20.00"), Map.of(300L, 2), Map.of(300L, new BigDecimal("20.00")));

        Map<Long, Long> top = capped.snapshot().topProductsByUnits();

        assertEquals(2, top.size(), "the limit should be honoured");
        assertEquals(java.util.List.of(200L, 300L), java.util.List.copyOf(top.keySet()),
                "busiest first, and the ordering must survive the map");
    }

    @Test
    @DisplayName("no increment is lost when many threads record orders at once")
    void countersAreLosslessUnderContention() throws Exception {
        int threads = 16;
        int ordersPerThread = 500;
        int products = 8;

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        try {
            for (int t = 0; t < threads; t++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < ordersPerThread; i++) {
                            long productId = i % products;
                            analytics.recordOrder(
                                    (long) i,
                                    new BigDecimal("1.00"),
                                    Map.of(productId, 1),
                                    Map.of(productId, new BigDecimal("1.00")));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "workers should finish promptly");
        } finally {
            pool.shutdownNow();
        }

        SalesSnapshot snapshot = analytics.snapshot();
        long expectedOrders = (long) threads * ordersPerThread;

        // The assertion a plain long field fails: increments are lost to the
        // read-modify-write race and the total comes out short, non-deterministically.
        assertEquals(expectedOrders, snapshot.ordersPlaced());
        assertEquals(0, BigDecimal.valueOf(expectedOrders).setScale(2).compareTo(snapshot.grossRevenue()));

        // And the assertion a get-then-put on the map fails: two threads racing
        // on a product's first sale each create an adder, one overwrites the
        // other, and that product's units are silently short.
        assertEquals(products, snapshot.distinctProductsSold());
        long totalUnits = snapshot.topProductsByUnits().values().stream().mapToLong(Long::longValue).sum();
        assertEquals(expectedOrders, totalUnits, "every unit should be attributed to exactly one product");
    }

    @Test
    @DisplayName("reset starts a new window rather than clearing history in place")
    void resetStartsANewWindow() throws InterruptedException {
        analytics.recordOrder(1L, new BigDecimal("50.00"), Map.of(1L, 2), Map.of(1L, new BigDecimal("50.00")));
        SalesSnapshot before = analytics.snapshot();

        // The window boundary is a timestamp, and the clock has to move for the
        // assertion below to be meaningful at millisecond granularity.
        Thread.sleep(5);
        analytics.reset();

        SalesSnapshot after = analytics.snapshot();

        assertEquals(0, after.ordersPlaced());
        assertEquals(0, after.distinctProductsSold());
        assertEquals(0, BigDecimal.ZERO.setScale(2).compareTo(after.grossRevenue()));
        assertTrue(after.since().isAfter(before.since()), "the window should have moved forward");
    }
}
