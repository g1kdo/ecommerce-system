package rw.smart.ecommerce.security.audit;

import jakarta.servlet.http.HttpServletRequest;

import java.util.List;

/**
 * Records what the security layer decided.
 *
 * Named for what it does from a caller's point of view — a filter, a login
 * endpoint or an authorization listener hands over an event and forgets about
 * it. Where the event ends up, and what happens when that fails, is entirely the
 * implementation's problem; see {@link MongoSecurityEventPublisher}.
 */
public interface SecurityEventPublisher {

    /**
     * Records one event against the current HTTP request.
     *
     * @param principal whoever the request claimed to be, or null when even that
     *                  could not be established
     * @param detail    why, in a sentence — never a credential or a token
     */
    void record(SecurityEventType type, String principal, HttpServletRequest request, String detail);

    /**
     * The same, for callers that have no request in hand - a listener reacting to
     * an application event, for instance. The request is recovered from the
     * request context when there is one, which is why this is a separate name
     * rather than an overload: the two differ only in a parameter that is
     * routinely null, and Java cannot tell them apart at that call site.
     */
    void recordFromContext(SecurityEventType type, String principal, String role, String detail);

    List<SecurityEvent> findRecent(int limit);

    List<SecurityEvent> findByPrincipal(String principal, int limit);

    List<SecurityEvent> findByType(SecurityEventType type, int limit);
}
