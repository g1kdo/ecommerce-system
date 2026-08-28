package rw.smart.ecommerce.core.event.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import rw.smart.ecommerce.config.AsyncConfig;
import rw.smart.ecommerce.core.audit.dao.OrderAuditRepository;
import rw.smart.ecommerce.core.event.OrderCreatedEvent;
import rw.smart.ecommerce.core.event.OrderStatusChangedEvent;
import rw.smart.ecommerce.core.event.ProductStockLowEvent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the order lifecycle to the audit trail, off the request thread.
 *
 * <h2>Why this is a listener and not three lines inside the service</h2>
 *
 * Before Phase 5 this write would have sat in {@code placeOrder}, inside the
 * checkout transaction, charging every customer a MongoDB round trip and — worse
 * — putting an optional dependency inside the one transaction in the system that
 * genuinely needs to commit. An unreachable document store would have taken the
 * checkout down with it.
 *
 * As an {@code AFTER_COMMIT} listener it cannot do either. It runs only if the
 * order committed, it runs on {@code eventExecutor} rather than the request
 * thread, and a failure here cannot roll anything back because there is nothing
 * left to roll back.
 *
 * <h2>Why the audit failure is logged and not retried</h2>
 *
 * Retrying inside the listener would occupy an event thread on a backoff loop,
 * and the pool it occupies has {@code CallerRunsPolicy} — so a store that is
 * down for a minute would push back-pressure onto request threads that have
 * nothing to do with auditing. The honest position is stated plainly below in
 * "delivery semantics".
 *
 * <h2>Delivery semantics, stated plainly</h2>
 *
 * At-most-once, in-process. A JVM that dies between commit and listener
 * execution loses the audit line, and there is no outbox to recover it from.
 * That is acceptable for this trail — the authoritative record of what was
 * ordered is the {@code orders} table, and this is a lifecycle log alongside it —
 * and it would <em>not</em> be acceptable for anything that moves money.
 * Upgrading to at-least-once needs a transactional outbox table drained by a
 * poller, or a broker; neither is in this project's scope.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderAuditListener {

    private static final String ORDER_CREATED = "ORDER_CREATED";
    private static final String ORDER_STATUS_CHANGED = "ORDER_STATUS_CHANGED";
    private static final String STOCK_LOW = "STOCK_LOW";

    private final OrderAuditRepository auditRepository;

    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCreated(OrderCreatedEvent event) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("totalAmount", event.totalAmount());
        detail.put("totalUnits", event.totalUnits());
        detail.put("lines", describeLines(event.lines()));

        write(ORDER_CREATED, event.orderId(), event.userId(), event.placedAt(), detail);
    }

    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        Map<String, Object> detail = new LinkedHashMap<>();
        // Stored as names, not ordinals. An ordinal is stable only until somebody
        // inserts a constant in the middle of the enum, at which point every
        // historical audit row silently means something else.
        detail.put("from", event.from().name());
        detail.put("to", event.to().name());
        detail.put("totalAmount", event.totalAmount());
        detail.put("lineCount", event.lineCount());
        detail.put("stockReturned", event.isCancellation());

        write(ORDER_STATUS_CHANGED, event.orderId(), event.userId(), event.changedAt(), detail);
    }

    /**
     * Stock warnings have no order id, and that is meaningful rather than
     * missing: the same product can fall below the threshold through a checkout,
     * an administrative correction or a cancelled order being restocked, and the
     * trail should show the fact rather than pick one of them to blame.
     */
    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStockLow(ProductStockLowEvent event) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("productId", event.productId());
        detail.put("productName", event.productName());
        detail.put("remainingQuantity", event.remainingQuantity());
        detail.put("threshold", event.threshold());
        detail.put("outOfStock", event.isOutOfStock());

        write(STOCK_LOW, null, null, event.detectedAt(), detail);
    }

    private List<Map<String, Object>> describeLines(List<OrderCreatedEvent.Line> lines) {
        return lines.stream()
                .map(line -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("productId", line.productId());
                    entry.put("productName", line.productName());
                    entry.put("quantity", line.quantity());
                    entry.put("unitPrice", line.unitPrice());
                    return entry;
                })
                .toList();
    }

    private void write(String eventType, Long orderId, Long userId, java.time.Instant at,
                       Map<String, Object> detail) {
        try {
            auditRepository.insert(eventType, orderId, userId, at, detail);
        } catch (RuntimeException e) {
            log.warn("Audit entry {} for order {} could not be written: {}", eventType, orderId, e.getMessage());
        }
    }
}
