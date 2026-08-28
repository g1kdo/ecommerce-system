package rw.smart.ecommerce.core.report.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.config.AsyncConfig;
import rw.smart.ecommerce.config.CacheConfig;
import rw.smart.ecommerce.core.audit.dao.CheckoutShortfallRepository;
import rw.smart.ecommerce.core.category.dao.CategoryRepository;
import rw.smart.ecommerce.core.order.dao.OrderItemRepository;
import rw.smart.ecommerce.core.order.dao.OrderRepository;
import rw.smart.ecommerce.core.order.enums.OrderStatus;
import rw.smart.ecommerce.core.product.dao.ProductRepository;
import rw.smart.ecommerce.core.report.dto.ReportDtos.CategoryRevenueResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.CategorySummaryResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.CustomerSpendResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.DailySalesResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.DashboardResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.MissedDemandResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.OrderStatusResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.StockShareResponse;
import rw.smart.ecommerce.core.report.dto.ReportDtos.TopProductResponse;
import rw.smart.ecommerce.core.report.service.ReportService;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.utils.exceptions.InvalidInputException;
import rw.smart.ecommerce.utils.pagination.PaginationSupport;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Reads only, and every one of them an aggregate.
 *
 * <h4>Transactions</h4>
 *
 * All {@code readOnly = true}. That is not decoration: it lets Hibernate skip
 * dirty-checking the persistence context at flush, and it lets PostgreSQL route
 * the statement as a read-only transaction. Neither matters for a point lookup;
 * both matter for a query that groups over the whole order history.
 *
 * <h4>Caching</h4>
 *
 * These are the most expensive reads in the relational store and the ones most
 * tolerant of being slightly old, which is exactly the shape a cache wants.
 *
 * Sales reports go in {@code SALES_REPORTS} and are never explicitly evicted —
 * every checkout changes them, so an eviction rule would keep the cache
 * permanently cold. They expire instead, and the report is a snapshot with a
 * five-minute staleness bound.
 *
 * Catalogue-shaped reports go in {@code CATALOGUE_REPORTS}, which the product,
 * category and inventory services do evict. An administrator who has just added
 * a product expects the catalogue summary to show it.
 *
 * Every key is built from the method's own arguments. A cache key that omits an
 * argument does not just return the wrong report, it returns another
 * administrator's window silently.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportServiceImpl implements ReportService {

    /** Windows are capped so one request cannot group over years of history. */
    private static final int MAX_WINDOW_DAYS = 366;

    /** What an unspecified window means: the last month. */
    private static final int DEFAULT_WINDOW_DAYS = 30;

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final CheckoutShortfallRepository shortfallRepository;
    private final PaginationSupport pagination;

    /**
     * The report fan-out pool. Injected by name rather than by type because
     * three {@code Executor} beans exist and picking the wrong one would put
     * blocking JDBC work on the access-log pool, whose rejection policy silently
     * discards.
     */
    @Qualifier(AsyncConfig.REPORT_EXECUTOR)
    private final Executor reportExecutor;

    /**
     * This bean, through its own proxy.
     *
     * The dashboard has to call the methods below <em>through Spring</em>, not
     * through {@code this}. A plain {@code this.dailySales(...)} is an internal
     * call: it never reaches the proxy, so {@code @Cacheable} does not consult
     * the cache and {@code @Transactional} opens no transaction — and the second
     * of those is not merely a lost optimisation here, because these calls run on
     * another thread where no transaction exists to inherit. The fan-out would
     * execute five uncached queries with no read-only transaction around any of
     * them, and nothing would look wrong.
     *
     * {@code @Lazy} breaks the constructor cycle that self-injection otherwise
     * creates. Lombok copies it onto the generated parameter — see
     * {@code lombok.config}.
     */
    @Lazy
    private final ReportService self;

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'dailySales:' + #from + ':' + #to")
    @Transactional(readOnly = true)
    public List<DailySalesResponse> dailySales(LocalDate from, LocalDate to) {
        Window window = Window.of(from, to);

        return orderRepository.findDailySales(window.start(), window.end()).stream()
                .map(DailySalesResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'ordersByStatus:' + #from + ':' + #to")
    @Transactional(readOnly = true)
    public List<OrderStatusResponse> ordersByStatus(LocalDate from, LocalDate to) {
        Window window = Window.of(from, to);

        return orderRepository.summarizeByStatus(window.start(), window.end()).stream()
                .map(OrderStatusResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'revenue:' + #from + ':' + #to")
    @Transactional(readOnly = true)
    public BigDecimal totalRevenue(LocalDate from, LocalDate to) {
        Window window = Window.of(from, to);

        return orderRepository.sumRevenueBetween(OrderStatus.CANCELLED, window.start(), window.end());
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'topProducts:' + #from + ':' + #to + ':' + #limit")
    @Transactional(readOnly = true)
    public List<TopProductResponse> topSellingProducts(LocalDate from, LocalDate to, Integer limit) {
        Window window = Window.of(from, to);

        return orderItemRepository
                .findTopSelling(OrderStatus.CANCELLED, window.start(), window.end(), pagination.limit(limit))
                .stream()
                .map(TopProductResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'categoryRevenue:' + #from + ':' + #to")
    @Transactional(readOnly = true)
    public List<CategoryRevenueResponse> revenueByCategory(LocalDate from, LocalDate to) {
        Window window = Window.of(from, to);

        return categoryRepository.findRevenueByCategory(window.start(), window.end()).stream()
                .map(CategoryRevenueResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.CATALOGUE_REPORTS, key = "'categorySummary'")
    @Transactional(readOnly = true)
    public List<CategorySummaryResponse> categorySummary() {
        return categoryRepository.summarize().stream()
                .map(CategorySummaryResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.CATALOGUE_REPORTS, key = "'stockDistribution:' + #categoryId")
    @Transactional(readOnly = true)
    public List<StockShareResponse> stockDistribution(Long categoryId) {
        return productRepository.findStockDistributionInCategory(categoryId).stream()
                .map(StockShareResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'topCustomers:' + #limit")
    @Transactional(readOnly = true)
    public List<CustomerSpendResponse> topCustomers(Integer limit) {
        return userRepository.findTopCustomers(OrderStatus.CANCELLED, pagination.limit(limit)).stream()
                .map(CustomerSpendResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'lapsedCustomers:' + #since + ':' + #limit")
    @Transactional(readOnly = true)
    public List<CustomerSpendResponse> lapsedCustomers(LocalDate since, Integer limit) {
        LocalDate cutoff = since == null ? LocalDate.now().minusDays(90) : since;

        return userRepository.findLapsedCustomers(cutoff.atStartOfDay(), boundedLimit(limit)).stream()
                .map(CustomerSpendResponse::from)
                .toList();
    }

    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'missedDemand:' + #since + ':' + #limit")
    @Transactional(readOnly = true)
    public List<MissedDemandResponse> missedDemand(LocalDate since, Integer limit) {
        LocalDate cutoff = since == null ? LocalDate.now().minusDays(DEFAULT_WINDOW_DAYS) : since;

        return shortfallRepository.summarizeMissedDemand(cutoff.atStartOfDay(), pagination.limit(limit)).stream()
                .map(MissedDemandResponse::from)
                .toList();
    }

    /**
     * Five independent aggregates, fanned out and joined.
     *
     * <h4>Why this is faster than five calls</h4>
     *
     * The queries do not depend on one another and every one of them is bound by
     * the database rather than by this JVM. Serially the wall time is their sum;
     * concurrently it is their maximum plus the fan-out overhead. Nothing here
     * makes any individual query faster — the win is entirely in not waiting for
     * each one before starting the next.
     *
     * <h4>Why an explicit executor and not the common pool</h4>
     *
     * {@code supplyAsync} with no executor uses {@code ForkJoinPool.commonPool()},
     * which is sized {@code availableProcessors() - 1}, shared with every
     * parallel stream in the JVM, and built for non-blocking CPU work. Parking
     * five threads there on blocking JDBC starves everything else in the process,
     * including any parallel stream in the same request. A named pool is also the
     * only way to put a ceiling on how many connections this can hold at once —
     * see the budget in {@code AsyncConfig}.
     *
     * <h4>Why {@code allOf} and not five {@code join}s in a row</h4>
     *
     * Joining them one after another would still start them all concurrently, so
     * the timing would be the same — but the first failure would abandon the
     * remaining futures mid-flight with their exceptions unobserved.
     * {@code allOf} waits for every one to settle, and each is unwrapped through
     * {@link #settle} so a single failure costs one empty panel rather than the
     * whole page.
     *
     * <h4>Why the result is not itself cached</h4>
     *
     * Each constituent already is, in {@code SALES_REPORTS}. Caching the
     * composite on top would double the memory for the same data and add a second
     * expiry schedule for the same numbers — and on a warm cache this method is
     * five cache hits, which is not worth a cache of its own.
     */
    @Override
    public DashboardResponse dashboard(LocalDate from, LocalDate to, Integer limit) {
        // Resolved once, before the fan-out, so all five panels describe the same
        // window even if the call spans midnight. Letting each task default its
        // own dates would let the daily-sales panel end on one day and the
        // revenue figure on the next.
        LocalDate resolvedTo = to == null ? LocalDate.now() : to;
        LocalDate resolvedFrom = from == null ? resolvedTo.minusDays(DEFAULT_WINDOW_DAYS) : from;

        long startedAt = System.nanoTime();

        CompletableFuture<BigDecimal> revenue =
                supply(() -> self.totalRevenue(resolvedFrom, resolvedTo));
        CompletableFuture<List<DailySalesResponse>> daily =
                supply(() -> self.dailySales(resolvedFrom, resolvedTo));
        CompletableFuture<List<OrderStatusResponse>> byStatus =
                supply(() -> self.ordersByStatus(resolvedFrom, resolvedTo));
        CompletableFuture<List<TopProductResponse>> topProducts =
                supply(() -> self.topSellingProducts(resolvedFrom, resolvedTo, limit));
        CompletableFuture<List<CategoryRevenueResponse>> byCategory =
                supply(() -> self.revenueByCategory(resolvedFrom, resolvedTo));
        CompletableFuture<List<CustomerSpendResponse>> topCustomers =
                supply(() -> self.topCustomers(limit));

        CompletableFuture.allOf(revenue, daily, byStatus, topProducts, byCategory, topCustomers).join();

        // A mutable flag rather than a functional fold: six settle() calls each
        // need to report failure, and threading an accumulator through them would
        // be more machinery than the thing it replaces. Confined to this frame,
        // written only by this thread - the futures have all completed by now.
        boolean[] failed = {false};

        DashboardResponse response = new DashboardResponse(
                resolvedFrom.toString(),
                resolvedTo.toString(),
                (System.nanoTime() - startedAt) / 1_000_000,
                false,
                settle(revenue, BigDecimal.ZERO, "totalRevenue", failed),
                settle(daily, List.of(), "dailySales", failed),
                settle(byStatus, List.of(), "ordersByStatus", failed),
                settle(topProducts, List.of(), "topSellingProducts", failed),
                settle(byCategory, List.of(), "revenueByCategory", failed),
                settle(topCustomers, List.of(), "topCustomers", failed));

        if (!failed[0]) return response;

        return new DashboardResponse(
                response.from(), response.to(), response.elapsedMs(), true,
                response.totalRevenue(), response.dailySales(), response.ordersByStatus(),
                response.topProducts(), response.revenueByCategory(), response.topCustomers());
    }

    private <T> CompletableFuture<T> supply(Supplier<T> query) {
        return CompletableFuture.supplyAsync(query, reportExecutor);
    }

    /**
     * Reads a completed future, substituting a neutral value if it failed.
     *
     * The future is guaranteed complete by the {@code allOf} above, so
     * {@code join} does not block here — it only unwraps. A failure is logged
     * with the panel that produced it, because "the dashboard was partial" is not
     * an actionable message and "topCustomers timed out" is.
     */
    private <T> T settle(CompletableFuture<T> future, T fallback, String panel, boolean[] failed) {
        try {
            return future.join();
        } catch (CompletionException | CancellationException e) {
            failed[0] = true;
            Throwable cause = e instanceof CompletionException ? e.getCause() : e;
            log.warn("Dashboard panel '{}' failed and was rendered empty: {}", panel,
                    cause == null ? e.toString() : cause.toString());
            return fallback;
        }
    }

    /**
     * The native queries take their row limit as a plain {@code LIMIT :limit}
     * rather than a {@code Pageable}, so the same bound has to be applied by
     * hand — a caller-supplied limit reaching the database unchecked is how a
     * report becomes a full table dump.
     */
    private int boundedLimit(Integer limit) {
        return (int) pagination.limit(limit).getPageSize();
    }

    /**
     * A resolved reporting window.
     *
     * {@code end} is the day after {@code to}, so the repository predicates can
     * all be {@code >= start AND < end}. Writing it as {@code BETWEEN from AND
     * to} instead would silently exclude everything that happened on the last day
     * after midnight, which is most of it.
     */
    private record Window(LocalDateTime start, LocalDateTime end) {

        static Window of(LocalDate from, LocalDate to) {
            LocalDate resolvedTo = to == null ? LocalDate.now() : to;
            LocalDate resolvedFrom = from == null ? resolvedTo.minusDays(DEFAULT_WINDOW_DAYS) : from;

            if (resolvedFrom.isAfter(resolvedTo))
                throw new InvalidInputException("Report window starts after it ends: " + resolvedFrom + " to " + resolvedTo);

            if (resolvedFrom.plusDays(MAX_WINDOW_DAYS).isBefore(resolvedTo))
                throw new InvalidInputException(
                        "Report window cannot exceed " + MAX_WINDOW_DAYS + " days; requested "
                                + resolvedFrom + " to " + resolvedTo);

            return new Window(resolvedFrom.atStartOfDay(), resolvedTo.plusDays(1).atStartOfDay());
        }
    }
}
