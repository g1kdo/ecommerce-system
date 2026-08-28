package rw.smart.ecommerce.core.event;

import rw.smart.ecommerce.core.order.enums.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An order that moved between states and committed there.
 *
 * One event covers every transition rather than one class per transition
 * ({@code OrderPaidEvent}, {@code OrderShippedEvent}, …). The transition matrix
 * lives in {@code OrderServiceImpl} and is the authority on which moves are
 * legal; mirroring it as a class hierarchy would create a second place to keep
 * in step, and the listeners that care about a specific move can read
 * {@link #to()} in one line.
 *
 * A scalar snapshot for the same reason as {@link OrderCreatedEvent}: the
 * listeners run after the session has closed.
 */
public record OrderStatusChangedEvent(
        Long orderId,
        Long userId,
        String userEmail,
        OrderStatus from,
        OrderStatus to,
        BigDecimal totalAmount,
        int lineCount,
        Instant changedAt) {

    /** True when this transition returned reserved stock to the shelf. */
    public boolean isCancellation() {
        return to == OrderStatus.CANCELLED;
    }
}
