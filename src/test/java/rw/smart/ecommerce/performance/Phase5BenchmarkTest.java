package rw.smart.ecommerce.performance;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import rw.smart.ecommerce.config.AsyncConfig;
import rw.smart.ecommerce.config.CacheConfig;
import rw.smart.ecommerce.core.analytics.SalesAnalyticsService;
import rw.smart.ecommerce.core.audit.dao.OrderAuditRepository;
import rw.smart.ecommerce.core.category.dao.CategoryRepository;
import rw.smart.ecommerce.core.category.model.Category;
import rw.smart.ecommerce.core.event.OrderCreatedEvent;
import rw.smart.ecommerce.core.event.listener.OrderAuditListener;
import rw.smart.ecommerce.core.event.listener.OrderNotificationListener;
import rw.smart.ecommerce.core.event.listener.SalesAnalyticsListener;
import rw.smart.ecommerce.core.inventory.dao.InventoryRepository;
import rw.smart.ecommerce.core.inventory.model.Inventory;
import rw.smart.ecommerce.core.order.dao.OrderRepository;
import rw.smart.ecommerce.core.product.dao.ProductRepository;
import rw.smart.ecommerce.core.product.model.Product;
import rw.smart.ecommerce.core.report.service.ReportService;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.ratelimit.RateLimitProperties;
import rw.smart.ecommerce.security.ratelimit.RateLimitRegistry;
import rw.smart.ecommerce.security.ratelimit.RateLimitTier;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * The measurement harness behind section 12 of {@code docs/performance-report.md}.
 *
 * <h4>Running it</h4>
 *
 * <pre>./mvnw -o test -Dtest=Phase5BenchmarkTest -Dbenchmark=true</pre>
 *
 * Gated on the system property for the same reason {@code Phase3BenchmarkTest}
 * is: a disabled test cannot be run at all, and a benchmark nobody can re-run is
 * a benchmark nobody should believe. It seeds its own fixtures, measures, prints
 * a markdown table, and removes what it created.
 *
 * <h4>What this can and cannot measure</h4>
 *
 * Four of the five measurements here are honest in-process before/after
 * comparisons — the same code, called two ways, on the same machine.
 *
 * The one thing this harness <b>cannot</b> produce is a throughput or percentile
 * figure under concurrent HTTP load. That needs a load generator driving a
 * running server and a profiler attached to it, and the procedure for doing so is
 * in the README rather than here. Section 12 of the report says which numbers
 * came from which, and does not blur the two.
 *
 * <h4>Environment</h4>
 *
 * Whatever machine runs it. The absolute numbers are not transferable; the
 * before/after ratios are, and those are what the report leads with.
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "benchmark", matches = "true",
        disabledReason = "Benchmark: run with -Dbenchmark=true")
@DisplayName("Phase 5 before/after measurements")
class Phase5BenchmarkTest {

    private static final int RUNS = 5;
    private static final int CATEGORIES = 3;
    private static final int PRODUCTS_PER_CATEGORY = 40;
    private static final int ORDERS = 300;
    private static final int LINES_PER_ORDER = 3;
    private static final String TAG = "bench5";

    /** Contention benchmark: threads and increments per thread. */
    private static final int CONTENDED_THREADS = 16;
    private static final int INCREMENTS_PER_THREAD = 200_000;

    /** Rate-limiter benchmark: how many consumptions to average over. */
    private static final int LIMITER_ITERATIONS = 1_000_000;

    /**
     * A bucket wide enough that nothing is ever refused, so the measurement is
     * of the permitted path. Not {@code Long.MAX_VALUE}: Bucket4j caps a refill
     * at one token per nanosecond, and a capacity near the long ceiling over a
     * one-minute period asks for tens of millions per nanosecond and is rejected
     * at construction.
     */
    private static final long WIDE_BUCKET = 2_000_000_000L;

    @Autowired private OrderRepository orderRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private InventoryRepository inventoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ReportService reportService;
    @Autowired private CacheManager cacheManager;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DataSource dataSource;

    @Autowired private OrderNotificationListener notificationListener;
    @Autowired private OrderAuditListener auditListener;
    @Autowired private SalesAnalyticsListener analyticsListener;
    @Autowired private SalesAnalyticsService analytics;
    @Autowired private OrderAuditRepository auditRepository;

    @Autowired
    @Qualifier(AsyncConfig.EVENT_EXECUTOR)
    private Executor eventExecutor;

    private static final List<String[]> RESULTS = new ArrayList<>();

    private static Long customerId;
    private static List<Long> categoryIds;
    private static List<Long> productIds;
    private static boolean seeded;

    @BeforeAll
    static void announce() {
        System.out.println("\n=== Phase 5 benchmark: seeding, measuring, cleaning up ===\n");
    }

    @AfterAll
    static void report() {
        System.out.println("\n| Measurement | Before | After | Change |");
        System.out.println("|---|---:|---:|---|");
        RESULTS.forEach(row -> System.out.printf("| %s | %s | %s | %s |%n",
                row[0], row[1], row[2], row[3]));
        System.out.println();
    }

    @Test
    @DisplayName("measures every Phase 5 optimization and prints the table")
    void measure() {
        // Ordered cheapest-first so a failure in the database-backed sections
        // still leaves the pure-JVM numbers on stdout.
        measureCounterContention();
        measureRateLimiterOverhead();
        measureConnectionAcquisition();

        seed();
        try {
            measureDashboardFanOut();
            measureSideEffectDispatch();
        } finally {
            cleanUp();
        }
    }

    // ------------------------------------------------------------------
    // 1. LongAdder against the alternatives it was chosen over
    // ------------------------------------------------------------------

    /**
     * Sixteen threads incrementing one counter, three ways.
     *
     * This is the measurement behind the claim in {@code SalesAnalyticsService}
     * that {@code LongAdder} is the right structure for a write-heavy counter.
     * The synchronized case is included because it is what the naive fix for a
     * lost-update bug looks like, and it is the one that shows the cost of a
     * monitor most clearly.
     */
    private void measureCounterContention() {
        long synchronizedNanos = timeContended(new SynchronizedCounter()::increment);
        long atomicNanos = timeContended(new AtomicLong()::incrementAndGet);
        long adderNanos = timeContended(new LongAdder()::increment);

        long total = (long) CONTENDED_THREADS * INCREMENTS_PER_THREAD;

        record("Counter, %d threads x %,d increments — synchronized".formatted(
                        CONTENDED_THREADS, INCREMENTS_PER_THREAD),
                ms(synchronizedNanos), "—", "%.1f ns/op".formatted((double) synchronizedNanos / total));

        record("Counter, same load — AtomicLong",
                ms(synchronizedNanos), ms(atomicNanos),
                "%.1fx faster than synchronized".formatted(ratio(synchronizedNanos, atomicNanos)));

        record("Counter, same load — LongAdder (chosen)",
                ms(atomicNanos), ms(adderNanos),
                "%.1fx faster than AtomicLong".formatted(ratio(atomicNanos, adderNanos)));
    }

    /** A plain long behind a monitor: the naive fix for a lost-update bug. */
    private static final class SynchronizedCounter {
        private long value;

        synchronized void increment() {
            value++;
        }
    }

    private long timeContended(Runnable increment) {
        // Warm-up on the same code path, so C2 has compiled it before the timed
        // run. Without this the first structure measured is always the slowest,
        // whichever one it happens to be.
        runContended(increment, INCREMENTS_PER_THREAD / 10);

        long started = System.nanoTime();
        runContended(increment, INCREMENTS_PER_THREAD);
        return System.nanoTime() - started;
    }

    private void runContended(Runnable increment, int iterations) {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(CONTENDED_THREADS);
        ExecutorService pool = Executors.newFixedThreadPool(CONTENDED_THREADS);

        try {
            for (int t = 0; t < CONTENDED_THREADS; t++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < iterations; i++) increment.run();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            if (!done.await(120, TimeUnit.SECONDS)) throw new IllegalStateException("contention run did not finish");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // 2. What the limiter costs a request that it allows
    // ------------------------------------------------------------------

    /**
     * The number that decides whether the limiter is worth having.
     *
     * A limiter is on the path of every request including the ones it permits,
     * so its cost has to be negligible against the work it protects. The
     * comparison is against the ~95 ms BCrypt verification that section 6.5 of
     * this report identified as the dominant per-request cost — if a permitted
     * request pays microseconds to avoid the possibility of paying that, the
     * trade is not close.
     */
    private void measureRateLimiterOverhead() {
        RateLimitProperties properties = new RateLimitProperties();
        RateLimitRegistry registry = new RateLimitRegistry(properties);

        // A bucket wide enough that nothing is refused: this measures the cost of
        // the permitted path, which is the one every real request takes.
        properties.getTiers().get(RateLimitTier.PUBLIC_READ).setCapacity(WIDE_BUCKET);
        properties.getTiers().get(RateLimitTier.PUBLIC_READ).setRefill(WIDE_BUCKET);

        for (int i = 0; i < LIMITER_ITERATIONS / 10; i++) {
            registry.tryConsume(RateLimitTier.PUBLIC_READ, "10.0.0.1");
        }

        long started = System.nanoTime();
        for (int i = 0; i < LIMITER_ITERATIONS; i++) {
            registry.tryConsume(RateLimitTier.PUBLIC_READ, "10.0.0.1");
        }
        long registryNanos = System.nanoTime() - started;

        // The bucket alone, with no map lookup, so the registry's share of the
        // cost is visible rather than assumed.
        Bucket bare = Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(WIDE_BUCKET)
                        .refillGreedy(WIDE_BUCKET, Duration.ofMinutes(1)).build())
                .build();

        for (int i = 0; i < LIMITER_ITERATIONS / 10; i++) bare.tryConsume(1);

        started = System.nanoTime();
        for (int i = 0; i < LIMITER_ITERATIONS; i++) bare.tryConsume(1);
        long bucketNanos = System.nanoTime() - started;

        record("Rate limiter — bucket consumption alone",
                "—", "%.0f ns/request".formatted((double) bucketNanos / LIMITER_ITERATIONS),
                "no map lookup");

        record("Rate limiter — full registry path (map + counters + bucket)",
                "0 ns (no limiter)",
                "%.0f ns/request".formatted((double) registryNanos / LIMITER_ITERATIONS),
                "the cost a permitted request pays");
    }

    // ------------------------------------------------------------------
    // 3. What a connection costs cold, and what it costs from the pool
    // ------------------------------------------------------------------

    /**
     * The argument for a fixed-size pool, in one measurement.
     *
     * The first {@code getConnection()} on a pool that has not opened one yet
     * pays a TCP handshake and a PostgreSQL backend fork. Every subsequent one is
     * a handoff from a queue. A variable-size pool re-pays the first number every
     * time it shrinks during a lull and has to grow again for the next burst;
     * {@code minimum-idle = maximum-pool-size} means it is paid once, at startup.
     *
     * Measured against the application's own {@code DataSource}, so this is the
     * configured pool rather than a synthetic one. The context has been up for a
     * while by now, so the pool is warm — the cold figure is taken from a
     * deliberately fresh physical connection.
     */
    private void measureConnectionAcquisition() {
        long cold = median(() -> time(() -> {
            // A brand-new pool of one, to force a physical connect. Built from
            // the running DataSource's own configuration so the comparison is
            // against the same server over the same transport.
            try (Connection connection = openFreshPhysicalConnection()) {
                connection.getMetaData().getDatabaseProductName();
            } catch (Exception e) {
                throw new IllegalStateException("cold connection failed", e);
            }
        }));

        long pooled = median(() -> time(() -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.getMetaData().getDatabaseProductName();
            } catch (Exception e) {
                throw new IllegalStateException("pooled connection failed", e);
            }
        }));

        record("Borrowing a database connection",
                ms(cold) + " (cold connect)", ms(pooled) + " (from a warm pool)",
                "%.0fx faster".formatted(ratio(cold, pooled)));
    }

    /**
     * Opens a physical connection outside the pool.
     *
     * Unwrapping the running {@code HikariDataSource} to reach its own
     * {@code getConnection()} would return a pooled one and measure nothing, so
     * this goes through the driver directly using the same URL and credentials.
     */
    private Connection openFreshPhysicalConnection() throws Exception {
        com.zaxxer.hikari.HikariDataSource hikari = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class);
        return java.sql.DriverManager.getConnection(
                hikari.getJdbcUrl(), hikari.getUsername(), hikari.getPassword());
    }

    // ------------------------------------------------------------------
    // 4. The dashboard, serial against fanned out
    // ------------------------------------------------------------------

    /**
     * Six independent aggregates, called one after another and then all at once.
     *
     * The cache is cleared before every timed run on both sides. Leaving it warm
     * would measure six cache hits against six cache hits, which is a real
     * property of the system and is not what this comparison is about.
     */
    private void measureDashboardFanOut() {
        LocalDate from = LocalDate.now().minusDays(60);
        LocalDate to = LocalDate.now();

        long serial = median(() -> {
            clearReportCaches();
            return time(() -> {
                reportService.totalRevenue(from, to);
                reportService.dailySales(from, to);
                reportService.ordersByStatus(from, to);
                reportService.topSellingProducts(from, to, 10);
                reportService.revenueByCategory(from, to);
                reportService.topCustomers(10);
            });
        });

        long parallel = median(() -> {
            clearReportCaches();
            return time(() -> reportService.dashboard(from, to, 10));
        });

        record("Dashboard, 6 aggregates over %d orders — cold cache".formatted(ORDERS),
                ms(serial) + " (sequential)", ms(parallel) + " (fanned out)",
                "%.2fx faster".formatted(ratio(serial, parallel)));

        // Warm too, because that is the state a real dashboard is usually in and
        // it is where the fan-out has almost nothing left to win.
        reportService.dashboard(from, to, 10);

        long warmSerial = median(() -> time(() -> {
            reportService.totalRevenue(from, to);
            reportService.dailySales(from, to);
            reportService.ordersByStatus(from, to);
            reportService.topSellingProducts(from, to, 10);
            reportService.revenueByCategory(from, to);
            reportService.topCustomers(10);
        }));

        long warmParallel = median(() -> time(() -> reportService.dashboard(from, to, 10)));

        record("Dashboard, same six — warm cache",
                ms(warmSerial) + " (sequential)", ms(warmParallel) + " (fanned out)",
                "%.2fx".formatted(ratio(warmSerial, warmParallel)));
    }

    private void clearReportCaches() {
        cacheManager.getCache(CacheConfig.SALES_REPORTS).clear();
        cacheManager.getCache(CacheConfig.CATALOGUE_REPORTS).clear();
    }

    // ------------------------------------------------------------------
    // 5. What the request thread no longer does
    // ------------------------------------------------------------------

    /**
     * The three order side effects, run inline and then handed to the executor.
     *
     * "Before" is what the request thread would pay if the listeners were
     * ordinary synchronous {@code @EventListener}s — the audit write to MongoDB
     * dominates it. "After" is what publishing costs the request thread now: a
     * submission to a bounded queue.
     *
     * The listeners are invoked directly rather than through the publisher.
     * Calling {@code publishEvent} would go through the proxy and land on the
     * executor, which is the thing being measured against, and there is no
     * synchronous mode to switch to for a comparison.
     *
     * <b>What this does not claim.</b> The work still happens — it has moved, not
     * vanished. This measures the latency a customer waits for, not the total
     * work the machine does, and under sustained load the event pool has to keep
     * up or the {@code CallerRunsPolicy} hands the cost straight back.
     */
    private void measureSideEffectDispatch() {
        OrderCreatedEvent event = sampleEvent();

        long inline = median(() -> time(() -> {
            notificationListener.onOrderCreated(event);
            auditListener.onOrderCreated(event);
            analyticsListener.onOrderCreated(event);
        }));

        long dispatched = median(() -> time(() -> {
            eventExecutor.execute(() -> notificationListener.onOrderCreated(event));
            eventExecutor.execute(() -> auditListener.onOrderCreated(event));
            eventExecutor.execute(() -> analyticsListener.onOrderCreated(event));
        }));

        record("Order side effects — cost to the request thread",
                ms(inline) + " (inline)", ms(dispatched) + " (handed to the pool)",
                "%.0fx less latency for the customer".formatted(ratio(inline, dispatched)));

        // Named separately so the report cannot be read as claiming the work
        // disappeared. It is the same work, done by a different thread.
        record("Order side effects — total work done",
                ms(inline), ms(inline), "unchanged; it moved off the request thread");
    }

    private OrderCreatedEvent sampleEvent() {
        List<OrderCreatedEvent.Line> lines = new ArrayList<>();
        for (int i = 0; i < LINES_PER_ORDER; i++) {
            lines.add(new OrderCreatedEvent.Line(
                    productIds.get(i), TAG + " Product " + i, 1 + i, new BigDecimal("19.99")));
        }

        return new OrderCreatedEvent(
                -1L, customerId, TAG + "-customer@example.test", "Benchmark Customer",
                new BigDecimal("59.97"), Instant.now(), List.copyOf(lines));
    }

    // ------------------------------------------------------------------
    // Measurement plumbing — the same protocol Phase3BenchmarkTest uses
    // ------------------------------------------------------------------

    private long median(Supplier<Long> timedRun) {
        timedRun.get();

        long[] timings = new long[RUNS];
        for (int run = 0; run < RUNS; run++) timings[run] = timedRun.get();

        Arrays.sort(timings);
        return timings[RUNS / 2];
    }

    private long time(Runnable work) {
        long started = System.nanoTime();
        work.run();
        return System.nanoTime() - started;
    }

    private void record(String label, String before, String after, String change) {
        RESULTS.add(new String[]{label, before, after, change});
        System.out.printf("  %-62s %22s -> %22s  (%s)%n", label, before, after, change);
    }

    private static double ratio(long before, long after) {
        return after == 0 ? Double.POSITIVE_INFINITY : (double) before / after;
    }

    private static String ms(long nanos) {
        return "%.3f ms".formatted(nanos / 1_000_000.0);
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------

    private void seed() {
        if (seeded) return;

        transactions.executeWithoutResult(status -> {
            User customer = new User();
            customer.setUsername(TAG + "-customer");
            customer.setEmail(TAG + "-customer@example.test");
            customer.setPasswordHash("not-a-real-hash");
            customer.setFullName("Benchmark Customer");
            customer.setRole(UserRole.CUSTOMER);
            customerId = userRepository.save(customer).getId();

            categoryIds = new ArrayList<>();
            productIds = new ArrayList<>();
            List<Product> products = new ArrayList<>();

            for (int c = 0; c < CATEGORIES; c++) {
                Category category = new Category();
                category.setName(TAG + " Category " + c);
                category.setDescription("Benchmark fixture");
                category = categoryRepository.save(category);
                categoryIds.add(category.getId());

                for (int p = 0; p < PRODUCTS_PER_CATEGORY; p++) {
                    Product product = new Product();
                    product.setName(TAG + " Product " + c + "-" + p);
                    product.setDescription("Benchmark fixture");
                    product.setPrice(BigDecimal.valueOf(5 + (p % 40)).setScale(2));
                    product.setSku(TAG.toUpperCase() + "-" + c + "-" + p);
                    product.setCategory(category);
                    Product saved = productRepository.save(product);

                    Inventory inventory = new Inventory();
                    inventory.setProduct(saved);
                    inventory.setQuantity(50 + p);
                    inventoryRepository.save(inventory);

                    products.add(saved);
                    productIds.add(saved.getId());
                }
            }

            rw.smart.ecommerce.core.order.enums.OrderStatus[] statuses =
                    rw.smart.ecommerce.core.order.enums.OrderStatus.values();

            for (int o = 0; o < ORDERS; o++) {
                rw.smart.ecommerce.core.order.model.Order order =
                        new rw.smart.ecommerce.core.order.model.Order();
                order.setUser(customer);
                order.setStatus(statuses[o % statuses.length]);
                order.setOrderDate(java.time.LocalDateTime.now().minusDays(o % 55).minusHours(o % 24));

                for (int line = 0; line < LINES_PER_ORDER; line++) {
                    Product product = products.get((o * LINES_PER_ORDER + line) % products.size());
                    rw.smart.ecommerce.core.order.model.item.OrderItem item =
                            new rw.smart.ecommerce.core.order.model.item.OrderItem();
                    item.setProduct(product);
                    item.setQuantity(1 + (line % 3));
                    item.setUnitPrice(product.getPrice());
                    order.addItem(item);
                }

                order.setTotalAmount(order.calculateTotal());
                orderRepository.save(order);
            }
        });

        seeded = true;
        System.out.printf("Seeded %d products, %d orders, %d order lines.%n%n",
                productIds.size(), ORDERS, ORDERS * LINES_PER_ORDER);
    }

    private void cleanUp() {
        transactions.executeWithoutResult(status -> {
            orderRepository.deleteAll(orderRepository.findByUserIdOrderByOrderDateDesc(customerId));
            productIds.forEach(id -> {
                inventoryRepository.findByProductId(id).ifPresent(inventoryRepository::delete);
                productRepository.deleteById(id);
            });
            categoryIds.forEach(categoryRepository::deleteById);
            userRepository.deleteById(customerId);
        });

        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
        analytics.reset();

        System.out.printf("Fixtures removed. Audit collection holds %d recent entries from this run.%n",
                auditRepository.findByOrder(-1L, 1000).size());
    }
}
