package rw.smart.ecommerce.security.abac;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.core.order.dao.OrderRepository;
import rw.smart.ecommerce.core.order.dao.projection.OrderAuthorizationView;
import rw.smart.ecommerce.core.order.enums.OrderStatus;
import rw.smart.ecommerce.core.review.dao.ReviewRepository;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.security.AppUserPrincipal;

import java.util.Optional;

/**
 * The attribute-based half of the authorization model.
 *
 * Roles answer <em>who is asking</em>. They cannot answer <em>whose order is
 * this</em>, <em>has it shipped yet</em> or <em>how much money does cancelling
 * it move</em>, and those are the questions that separate a customer looking at
 * their own history from one walking the id space of everybody else's. Each
 * method here answers one of them, and is called from a {@code @PreAuthorize}
 * expression as {@code @securityService.canViewOrder(#id, authentication)}.
 *
 * <h2>Rules these methods follow</h2>
 *
 * <b>Deny by default.</b> An unauthenticated caller, an unrecognised principal
 * type, a null id and a resource that does not exist all return {@code false}.
 * A missing resource in particular: answering "not found" to a caller who was
 * never entitled to know either way turns the endpoint into a probe for which
 * ids exist.
 *
 * <b>Read the account, not the token, for anything that can change.</b> The role
 * and id are taken from the signed claims — they were true when the token was
 * minted and are cheap. Account status is not: disabling an account has to take
 * effect now, not whenever the holder's token happens to expire, so
 * {@link #isActive} goes to the database.
 *
 * <b>One scalar read per decision.</b> These run before the handler they guard,
 * on every request. See {@code OrderRepository.findAuthorizationViewById} for
 * why the entity is deliberately not loaded.
 *
 * <h2>Why a bean and not SpEL in the annotation</h2>
 *
 * Ownership rules written inline would be duplicated across REST and GraphQL,
 * they would be unreachable from a unit test, and a typo in a SpEL string fails
 * at runtime rather than at compile time — silently permitting, if the
 * expression happens to evaluate truthy. As methods they are ordinary Java: one
 * definition, callable from both surfaces, and testable.
 *
 * <h2>Why every annotation reads {@code isAuthenticated() and @securityService…}</h2>
 *
 * The leading {@code isAuthenticated()} is not redundant with the deny-by-default
 * rule above, and removing it changes what an unauthenticated caller is told.
 *
 * With no principal present, Spring Security's expression root raises
 * {@code AuthenticationCredentialsNotFoundException} the moment anything asks it
 * for the authentication. Reached through a <em>method</em> on the root —
 * {@code isAuthenticated()}, {@code hasRole(…)} — that exception propagates as
 * itself and is translated into a 401. Reached by evaluating the
 * {@code authentication} <em>property</em>, which is what passing it to a method
 * here requires, SpEL wraps it in an evaluation exception: the caller is then
 * told the server had an internal error rather than told to sign in.
 *
 * SpEL's {@code and} short-circuits, so the guard also means the property is
 * never read in the case that would wrap. It looks like belt and braces. It is
 * the difference between a 401 and a 500.
 */
@Slf4j
@Component("securityService")
@RequiredArgsConstructor
public class SecurityService {

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final ReviewRepository reviewRepository;
    private final AbacProperties abacProperties;

    // ---------------- Identity ----------------

    /**
     * The caller is the account they are asking about.
     *
     * The comparison is on the id carried in the principal, never on the path
     * value being trusted — which is the whole point of the check.
     */
    public boolean isSelf(Long userId, Authentication authentication) {
        return principal(authentication)
                .map(caller -> userId != null && userId.equals(caller.getId()))
                .orElse(false);
    }

    /** Has the {@code ADMIN} role. */
    public boolean isAdmin(Authentication authentication) {
        return hasRole(authentication, UserRole.ADMIN);
    }

    /** Operational access: {@code ADMIN} or {@code STAFF}. */
    public boolean isOperator(Authentication authentication) {
        return hasRole(authentication, UserRole.ADMIN) || hasRole(authentication, UserRole.STAFF);
    }

    /**
     * The account is still enabled, checked against the database rather than the
     * token.
     *
     * A token is a statement about the past. Disabling an account has to remove
     * access immediately, not once every token minted before the change has
     * expired, and that is only possible by reading the account now.
     */
    @Transactional(readOnly = true)
    public boolean isActive(Authentication authentication) {
        return principal(authentication)
                .flatMap(caller -> userRepository.findById(caller.getId()))
                .map(user -> user.isEnabled())
                .orElse(false);
    }

    // ---------------- Orders ----------------

    /** The caller placed this order. */
    @Transactional(readOnly = true)
    public boolean isOrderOwner(Long orderId, Authentication authentication) {
        if (orderId == null) return false;

        return principal(authentication)
                .flatMap(caller -> orderRepository.findOwnerIdById(orderId)
                        .map(ownerId -> ownerId.equals(caller.getId())))
                .orElse(false);
    }

    /**
     * Reading one order: the customer who placed it, or anyone with operational
     * duty over it.
     *
     * Without this the order endpoints are an enumeration: authenticate as
     * anybody, then walk the ids and read every customer's basket, address and
     * spend.
     */
    @Transactional(readOnly = true)
    public boolean canViewOrder(Long orderId, Authentication authentication) {
        return isOperator(authentication) || isOrderOwner(orderId, authentication);
    }

    /**
     * The caller may act in the named account's name.
     *
     * The primitive behind every endpoint whose <em>request body</em> carries a
     * user id — placing an order, submitting a review. Without it, any
     * authenticated caller can act as anybody: the order is placed, the stock
     * reserved, the total lands on a stranger's history, and nothing in the
     * request was invalid. A customer may name only themselves; an operator may
     * act on a customer's behalf, which is what a phone order is.
     */
    public boolean canActAs(Long userId, Authentication authentication) {
        return isOperator(authentication) || isSelf(userId, authentication);
    }

    /**
     * Placing an order billed to a given account.
     *
     * Named for its call site rather than folded into {@link #canActAs}, and
     * kept as a method of its own so that placing an order can grow a condition
     * — a spending cap, a verified address — without that condition silently
     * appearing on every other endpoint that happens to share the rule today.
     */
    public boolean canPlaceOrderFor(Long userId, Authentication authentication) {
        return canActAs(userId, authentication);
    }

    /** Reading an account's order history — the same rule, applied to the list. */
    public boolean canReadHistoryOf(Long userId, Authentication authentication) {
        return canActAs(userId, authentication);
    }

    /**
     * Moving an order to a new status.
     *
     * Three attributes decide it — the caller's role, the target status and the
     * order's value — and the interesting case is the third.
     *
     * A {@code STAFF} member advancing an order through the fulfilment states is
     * routine. Cancelling one that has already been paid for is not: it reverses
     * a payment, and the amount reversed is worth putting a ceiling under.
     * Above {@code app.security.abac.staff-cancellation-limit} it becomes an
     * {@code ADMIN} decision.
     *
     * This is the least-privilege rule that a role check alone could not express:
     * the same person, performing the same operation, permitted or refused
     * according to a property of the resource.
     */
    @Transactional(readOnly = true)
    public boolean canTransitionOrder(Long orderId, OrderStatus target, Authentication authentication) {
        if (orderId == null || target == null) return false;
        if (isAdmin(authentication)) return true;
        if (!hasRole(authentication, UserRole.STAFF)) return false;

        Optional<OrderAuthorizationView> order = orderRepository.findAuthorizationViewById(orderId);
        if (order.isEmpty()) return false;

        OrderAuthorizationView view = order.get();
        boolean reversesAPayment = target == OrderStatus.CANCELLED && view.getStatus() != OrderStatus.PENDING;
        if (!reversesAPayment) return true;

        boolean withinLimit = view.getTotalAmount() != null
                && view.getTotalAmount().compareTo(abacProperties.getStaffCancellationLimit()) <= 0;

        if (!withinLimit) {
            log.info("Refused a STAFF cancellation of order {}: {} exceeds the {} limit",
                    orderId, view.getTotalAmount(), abacProperties.getStaffCancellationLimit());
        }
        return withinLimit;
    }

    /**
     * A customer cancelling their own order.
     *
     * Ownership is not enough on its own — the order's state is the other half.
     * Once it is paid for or dispatched, cancellation stops being a change of
     * mind and becomes a refund or a recall, which is somebody else's decision.
     */
    @Transactional(readOnly = true)
    public boolean canCancelOwnOrder(Long orderId, Authentication authentication) {
        if (orderId == null) return false;

        return principal(authentication)
                .flatMap(caller -> orderRepository.findAuthorizationViewById(orderId)
                        .map(view -> view.getOwnerId().equals(caller.getId())
                                && view.getStatus() == OrderStatus.PENDING))
                .orElse(false);
    }

    // ---------------- Reviews ----------------

    /**
     * The caller wrote this review.
     *
     * Reviews live in the document store and are linked to the relational
     * {@code users} row by value rather than by a foreign key, so this is the
     * only thing that ties one to its author.
     */
    public boolean isReviewAuthor(String reviewId, Authentication authentication) {
        if (reviewId == null || reviewId.isBlank()) return false;

        return principal(authentication)
                .flatMap(caller -> reviewRepository.findById(reviewId)
                        .map(review -> caller.getId().equals(review.getUserId())))
                .orElse(false);
    }

    /** Deleting a review: its author, or a moderator. */
    public boolean canDeleteReview(String reviewId, Authentication authentication) {
        return isOperator(authentication) || isReviewAuthor(reviewId, authentication);
    }

    // ---------------- Internals ----------------

    /**
     * The caller as this application's own principal, or empty.
     *
     * Empty covers three cases that all mean the same thing here: nobody is
     * authenticated, the anonymous token is in place, or the principal is some
     * other type entirely. Returning empty rather than throwing is what makes
     * every rule above deny by default.
     */
    private Optional<AppUserPrincipal> principal(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) return Optional.empty();

        return authentication.getPrincipal() instanceof AppUserPrincipal caller
                ? Optional.of(caller)
                : Optional.empty();
    }

    /**
     * Role checks read the granted authorities, not the principal.
     *
     * The ownership rules above genuinely need an {@link AppUserPrincipal},
     * because only it carries the account id. A role check does not: the
     * authority is the standard, mechanism-independent way Spring Security
     * expresses a role, and reading the principal's own field instead would tie
     * every role check to one authentication path.
     *
     * That difference is not academic. It is what lets these predicates hold for
     * a caller authenticated some other way — a test principal, a future
     * mechanism — and the first symptom of getting it wrong is a rule that
     * silently denies rather than one that fails loudly.
     */
    private boolean hasRole(Authentication authentication, UserRole role) {
        if (authentication == null || !authentication.isAuthenticated()) return false;

        String authority = "ROLE_" + role.name();
        return authentication.getAuthorities().stream()
                .anyMatch(granted -> authority.equals(granted.getAuthority()));
    }
}
