package rw.smart.ecommerce.core.event.listener;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import rw.smart.ecommerce.config.AsyncConfig;
import rw.smart.ecommerce.core.event.OrderCreatedEvent;
import rw.smart.ecommerce.core.event.OrderStatusChangedEvent;

/**
 * Customer-facing notifications for order lifecycle events.
 *
 * <h2>Why {@code AFTER_COMMIT}, and why that is not a preference</h2>
 *
 * A plain {@code @EventListener} fires <b>synchronously, inside the publisher's
 * transaction</b>. {@code placeOrder} publishes after saving the order, but at
 * that moment nothing is durable: a constraint violation at flush, a later line
 * failing its stock reservation, or the fifteen-second checkout timeout expiring
 * will all roll the whole thing back. A plain listener therefore sends a
 * confirmation for an order that then ceases to exist, and there is no way to
 * unsend it.
 *
 * {@code AFTER_COMMIT} registers the callback with the transaction
 * synchronization manager and runs it only once the commit has actually
 * succeeded. Every message this class sends corresponds to a durable order.
 *
 * <h2>Why {@code @Async} on top of that</h2>
 *
 * {@code AFTER_COMMIT} on its own still runs on the <b>request thread</b> —
 * after the commit, but before the response is written — so the customer still
 * waits for it. Correctness comes from the phase; the latency comes from
 * {@code @Async}, which hands the work to {@code eventExecutor} and lets the
 * response return at commit.
 *
 * <h2>Two consequences of that combination, handled here</h2>
 *
 * <b>No transaction, and no session.</b> The synchronization callback fires
 * after commit and the async hand-off leaves the transactional context
 * completely, so there is no transaction here and — with
 * {@code open-in-view=false} — no Hibernate session either. This listener needs
 * neither, because the event carries scalars. A listener added later that does
 * need the database must open its own with
 * {@code @Transactional(propagation = REQUIRES_NEW)}, and must first weigh that
 * against the connection budget documented in {@code AsyncConfig}.
 *
 * <b>Nowhere for an exception to go.</b> The request returned before this ran,
 * so a throw here reaches only {@code AsyncConfig}'s uncaught handler. Failures
 * are caught and logged instead: a mail server having a bad afternoon is not a
 * reason to make noise that looks like a failed order.
 *
 * <h2>What this deliberately does not do</h2>
 *
 * There is no mail dependency in this project and adding one is outside the
 * agreed dependency set, so dispatch is a logged stub with the real payload
 * assembled. The seam is what matters: swapping the log line for a
 * {@code JavaMailSender} call is a one-method change that touches no service, no
 * controller and no transaction.
 */
@Slf4j
@Component
public class OrderNotificationListener {

    /**
     * {@code fallbackExecution} is left at its default of {@code false}, which is
     * worth knowing rather than discovering: an event published with no
     * transaction in progress is <b>silently dropped</b> by a
     * {@code @TransactionalEventListener}. That is the right behaviour here — an
     * order confirmation outside a committed transaction would be a confirmation
     * for something that never happened — but it also means a test that publishes
     * this event without a transaction will see nothing and look broken.
     */
    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCreated(OrderCreatedEvent event) {
        try {
            log.info("Order confirmation queued for {} <{}>: order {}, {} line(s), total {}",
                    event.userName(),
                    event.userEmail(),
                    event.orderId(),
                    event.lines().size(),
                    event.totalAmount());

            dispatch(event.userEmail(),
                    "Your order #" + event.orderId() + " is confirmed",
                    buildConfirmationBody(event));

        } catch (RuntimeException e) {
            // Deliberately swallowed. The order is committed and the customer has
            // their response; a notification failure is an operator's problem.
            log.warn("Order confirmation for order {} could not be dispatched: {}",
                    event.orderId(), e.getMessage());
        }
    }

    /**
     * Status changes are notified selectively. A customer wants to know their
     * order shipped; nobody wants an e-mail saying it moved from PENDING to PAID
     * three seconds after they paid for it.
     */
    @Async(AsyncConfig.EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        try {
            switch (event.to()) {
                case SHIPPED -> dispatch(event.userEmail(),
                        "Your order #" + event.orderId() + " has shipped",
                        "Order " + event.orderId() + " is on its way.");

                case DELIVERED -> dispatch(event.userEmail(),
                        "Your order #" + event.orderId() + " was delivered",
                        "Order " + event.orderId() + " has been delivered.");

                case CANCELLED -> dispatch(event.userEmail(),
                        "Your order #" + event.orderId() + " was cancelled",
                        "Order " + event.orderId() + " was cancelled and "
                                + event.lineCount() + " line(s) returned to stock.");

                // PENDING and PAID are transitions the customer just performed
                // themselves and already saw the response for.
                default -> log.debug("No notification defined for {} -> {} on order {}",
                        event.from(), event.to(), event.orderId());
            }
        } catch (RuntimeException e) {
            log.warn("Status notification for order {} could not be dispatched: {}",
                    event.orderId(), e.getMessage());
        }
    }

    private String buildConfirmationBody(OrderCreatedEvent event) {
        StringBuilder body = new StringBuilder("Thank you for your order.\n\n");
        for (OrderCreatedEvent.Line line : event.lines()) {
            body.append("  ").append(line.quantity()).append(" x ").append(line.productName())
                    .append(" @ ").append(line.unitPrice()).append('\n');
        }
        return body.append("\nTotal: ").append(event.totalAmount()).toString();
    }

    /**
     * The seam described in the class notes. Replace the body with a real
     * transport and nothing above this line changes.
     */
    private void dispatch(String recipient, String subject, String body) {
        log.info("[notification] to={} subject=\"{}\" bytes={}", recipient, subject, body.length());
    }
}
