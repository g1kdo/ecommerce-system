package rw.smart.ecommerce.core.event;

import rw.smart.ecommerce.core.order.model.Order;
import rw.smart.ecommerce.core.order.model.item.OrderItem;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * A checkout that committed.
 *
 * <h2>Why this is a record of scalars and not the {@code Order} entity</h2>
 *
 * Every listener for this event runs on another thread, after the transaction
 * has committed and the persistence context has closed. Handing a managed entity
 * across that boundary is the classic way to produce a
 * {@code LazyInitializationException} — and a particularly nasty one, because
 * whether it throws depends on which associations happened to be initialised
 * before the session closed, so it passes in a test and fails under load.
 *
 * Snapshotting into an immutable record removes the question. Nothing here is a
 * proxy, nothing here can trigger a query, and the value a listener reads is the
 * value at commit rather than whatever the row says by the time the listener
 * gets to it. The same shape also means these events could be serialised onto a
 * broker later without changing a line of listener code.
 *
 * <h2>Why the lines are copied in</h2>
 *
 * The analytics listener counts units per product and the audit listener records
 * what was bought. Both would otherwise have to re-read the order — turning a
 * side effect that costs nothing into one that costs a database round trip on a
 * pool the listeners are deliberately kept away from.
 */
public record OrderCreatedEvent(
        Long orderId,
        Long userId,
        String userEmail,
        String userName,
        BigDecimal totalAmount,
        Instant placedAt,
        List<Line> lines) {

    /** One order line, flattened. Product name included so no lookup is needed. */
    public record Line(Long productId, String productName, int quantity, BigDecimal unitPrice) {
    }

    /**
     * Built inside the transaction, while the entity graph is still live and
     * every association can be walked safely.
     *
     * {@code List.copyOf} rather than the entity's own list: the returned view of
     * a Hibernate {@code PersistentBag} stays attached to the session, so sharing
     * it would defeat the whole point of the snapshot.
     */
    public static OrderCreatedEvent from(Order order) {
        List<Line> lines = order.getItems().stream()
                .map(OrderCreatedEvent::toLine)
                .toList();

        return new OrderCreatedEvent(
                order.getId(),
                order.getUser().getId(),
                order.getUser().getEmail(),
                order.getUser().getFullName(),
                order.getTotalAmount(),
                Instant.now(),
                List.copyOf(lines));
    }

    private static Line toLine(OrderItem item) {
        return new Line(
                item.getProduct().getId(),
                item.getProduct().getName(),
                item.getQuantity(),
                item.getUnitPrice());
    }

    /** Total units across every line — what the analytics listener adds up. */
    public int totalUnits() {
        return lines.stream().mapToInt(Line::quantity).sum();
    }
}
