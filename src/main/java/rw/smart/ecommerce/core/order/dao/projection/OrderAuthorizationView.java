package rw.smart.ecommerce.core.order.dao.projection;

import rw.smart.ecommerce.core.order.enums.OrderStatus;

import java.math.BigDecimal;

/**
 * The three facts about an order that an authorization decision needs: who owns
 * it, what state it is in, and what it is worth.
 *
 * A projection rather than the entity because this is read on the request path,
 * before the handler it guards. Loading the aggregate would pull in its lines
 * and each line's product, which would make the check cost more than the query
 * it protects — and none of that data can change the answer.
 */
public interface OrderAuthorizationView {

    Long getOwnerId();

    OrderStatus getStatus();

    BigDecimal getTotalAmount();
}
