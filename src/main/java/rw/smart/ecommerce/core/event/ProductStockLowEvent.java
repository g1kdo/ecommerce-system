package rw.smart.ecommerce.core.event;

import java.time.Instant;

/**
 * A product that has fallen to or below the reorder threshold.
 *
 * <h2>Where this is detected, and where it deliberately is not</h2>
 *
 * Detection happens inside the checkout transaction, in one batched query over
 * only the products that order touched — see
 * {@code InventoryRepository.findLowStockAmong}. In the ordinary case it returns
 * no rows and costs an index probe.
 *
 * It is <em>not</em> detected in the listener, and that is the whole point. A
 * listener that had to read stock levels would need a JDBC connection, and the
 * event executor is sized on the promise that its tasks take none — see
 * {@code AsyncConfig}. Doing the read where a connection is already held, then
 * shipping the answer as a scalar, is what keeps that promise.
 *
 * <h2>Why an event rather than a log line</h2>
 *
 * "Stock is low" is a fact several parties want and none of them is checkout's
 * concern: the operations dashboard counts it, an audit trail records it, and a
 * future reorder integration would act on it. Publishing it once and letting
 * listeners subscribe is what stops each of those from being another branch
 * inside {@code placeOrder}.
 */
public record ProductStockLowEvent(
        Long productId,
        String productName,
        int remainingQuantity,
        int threshold,
        Instant detectedAt) {

    /** Nothing left at all, which is worth distinguishing from merely low. */
    public boolean isOutOfStock() {
        return remainingQuantity <= 0;
    }
}
