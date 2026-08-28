package rw.smart.ecommerce.core.event.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import rw.smart.ecommerce.config.AsyncConfig;
import rw.smart.ecommerce.core.analytics.SalesAnalyticsService;
import rw.smart.ecommerce.core.event.OrderCreatedEvent;
import rw.smart.ecommerce.core.event.OrderStatusChangedEvent;
import rw.smart.ecommerce.core.event.ProductStockLowEvent;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * Feeds the in-memory counters in {@link SalesAnalyticsService}.
 *
 * <h2>Why this is async when the work is a handful of {@code LongAdder} calls</h2>
 *
 * It genuinely does not need to be, on its own. It is async because it is on the
 * same event as the other two listeners, and Spring runs listeners for one event
 * <b>sequentially on the publishing thread</b> unless each is {@code @Async}. A
 * synchronous counter update would therefore be queued behind — and delayed by —
 * the audit listener's MongoDB round trip, which is the exact latency this whole
 * design removes. Marking every listener on an event async is what makes them
 * independent rather than a chain.
 *
 * <h2>What ordering guarantee this gives up, and why that is fine here</h2>
 *
 * With three async listeners on one event there is no ordering between them: the
 * analytics counter may be updated before or after the audit row is written.
 * Nothing here depends on the other two, and the counters are commutative — the
 * only property they need. A side effect that <em>did</em> depend on another
 * would have to be composed inside one listener, not spread across two and left
 * to the scheduler.
 *
 * <h2>Local maps, not concurrent ones</h2>
 *
 * The per-product tallies built below are plain {@link HashMap}s. They are
 * confined to this stack frame and are handed to the counter service, which
 * reads them and never retains them, so no other thread can observe them and a
 * concurrent map would buy nothing but allocation. Thread safety lives in the
 * structure that is actually shared — see {@code SalesAnalyticsService}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesAnalyticsListener {

    private final SalesAnalyticsService analytics;

    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCreated(OrderCreatedEvent event) {
        try {
            Map<Long, Integer> units = new HashMap<>();
            Map<Long, BigDecimal> revenue = new HashMap<>();

            for (OrderCreatedEvent.Line line : event.lines()) {
                units.merge(line.productId(), line.quantity(), Integer::sum);
                revenue.merge(line.productId(),
                        line.unitPrice().multiply(BigDecimal.valueOf(line.quantity())),
                        BigDecimal::add);
            }

            analytics.recordOrder(event.orderId(), event.totalAmount(), units, revenue);

        } catch (RuntimeException e) {
            log.warn("Analytics for order {} could not be recorded: {}", event.orderId(), e.getMessage());
        }
    }

    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (!event.isCancellation()) return;

        try {
            analytics.recordCancellation(event.orderId(), event.totalAmount());
        } catch (RuntimeException e) {
            log.warn("Cancellation analytics for order {} could not be recorded: {}",
                    event.orderId(), e.getMessage());
        }
    }

    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStockLow(ProductStockLowEvent event) {
        try {
            analytics.recordLowStock(event.productId());

            if (event.isOutOfStock()) {
                log.warn("Product {} ({}) is out of stock", event.productId(), event.productName());
            } else {
                log.info("Product {} ({}) is low on stock: {} left, threshold {}",
                        event.productId(), event.productName(),
                        event.remainingQuantity(), event.threshold());
            }
        } catch (RuntimeException e) {
            log.warn("Low-stock analytics for product {} could not be recorded: {}",
                    event.productId(), e.getMessage());
        }
    }
}
