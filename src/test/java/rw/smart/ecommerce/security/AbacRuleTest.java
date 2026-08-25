package rw.smart.ecommerce.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import rw.smart.ecommerce.core.order.dao.OrderRepository;
import rw.smart.ecommerce.core.order.enums.OrderStatus;
import rw.smart.ecommerce.core.order.model.Order;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.abac.SecurityService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The attribute-based rules, exercised against real rows.
 *
 * These are worth testing directly rather than only through the endpoints they
 * guard. A rule that wrongly returns {@code true} does not throw, log or fail a
 * build — it silently hands one customer another's order, and the only place
 * that shows up is here.
 *
 * The cases chosen are the ones where a role check alone would give the wrong
 * answer: ownership, resource state, and the monetary ceiling on a staff
 * cancellation.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("ABAC ownership, resource state and least privilege")
class AbacRuleTest {

    @Autowired
    private SecurityService securityService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<Long> createdOrders = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    private User owner;
    private User stranger;
    private User staff;
    private User admin;

    @BeforeEach
    void setUp() {
        owner = persistUser(UserRole.CUSTOMER);
        stranger = persistUser(UserRole.CUSTOMER);
        staff = persistUser(UserRole.STAFF);
        admin = persistUser(UserRole.ADMIN);
    }

    @AfterEach
    void tearDown() {
        createdOrders.forEach(orderRepository::deleteById);
        createdUsers.forEach(userRepository::deleteById);
        createdOrders.clear();
        createdUsers.clear();
    }

    // ---------------- Ownership ----------------

    @Test
    @DisplayName("a customer may read their own order and not a stranger's")
    void ownershipDecidesOrderReads() {
        Long orderId = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("42.00"));

        assertTrue(securityService.canViewOrder(orderId, as(owner)),
                "the customer who placed the order must be able to read it");
        assertFalse(securityService.canViewOrder(orderId, as(stranger)),
                "a signed-in stranger must not read someone else's order - this is the "
                        + "enumeration the rule exists to stop");
    }

    @Test
    @DisplayName("staff and admin read any order, because they have to fulfil it")
    void operatorsMayReadAnyOrder() {
        Long orderId = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("42.00"));

        assertTrue(securityService.canViewOrder(orderId, as(staff)));
        assertTrue(securityService.canViewOrder(orderId, as(admin)));
    }

    @Test
    @DisplayName("an order that does not exist is refused, not reported as missing")
    void absentResourceDeniesRatherThanDiscloses() {
        // Answering "not found" to a caller who was never entitled to know either
        // way turns the endpoint into a probe for which ids exist.
        assertFalse(securityService.canViewOrder(Long.MAX_VALUE, as(stranger)));
        assertFalse(securityService.isOrderOwner(Long.MAX_VALUE, as(owner)));
    }

    @Test
    @DisplayName("nobody at all is refused everything")
    void unauthenticatedIsDeniedByDefault() {
        Long orderId = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("42.00"));

        assertFalse(securityService.canViewOrder(orderId, null));
        assertFalse(securityService.isOperator(null));
        assertFalse(securityService.canActAs(owner.getId(), null));
    }

    @Test
    @DisplayName("a customer may act only in their own name")
    void actingAsAnotherAccountIsRefused() {
        assertTrue(securityService.canActAs(owner.getId(), as(owner)));
        assertFalse(securityService.canActAs(stranger.getId(), as(owner)),
                "without this, any signed-in caller could place an order or post a "
                        + "review under someone else's account");
        assertTrue(securityService.canActAs(owner.getId(), as(staff)),
                "an operator acting on a customer's behalf is what a phone order is");
    }

    // ---------------- Resource state ----------------

    @Test
    @DisplayName("a customer may cancel their own order only while it is PENDING")
    void resourceStateNarrowsOwnership() {
        Long pending = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("42.00"));
        Long shipped = persistOrder(owner, OrderStatus.SHIPPED, new BigDecimal("42.00"));

        assertTrue(securityService.canCancelOwnOrder(pending, as(owner)));
        assertFalse(securityService.canCancelOwnOrder(shipped, as(owner)),
                "once dispatched, cancelling is a recall rather than a change of mind");
        assertFalse(securityService.canCancelOwnOrder(pending, as(stranger)),
                "state does not substitute for ownership");
    }

    // ---------------- Least privilege on value ----------------

    @Test
    @DisplayName("staff may cancel a paid order under the limit but not over it")
    void monetaryCeilingSeparatesStaffFromAdmin() {
        // application-test.properties sets the ceiling to 100.00.
        Long small = persistOrder(owner, OrderStatus.PAID, new BigDecimal("50.00"));
        Long large = persistOrder(owner, OrderStatus.PAID, new BigDecimal("5000.00"));

        assertTrue(securityService.canTransitionOrder(small, OrderStatus.CANCELLED, as(staff)),
                "a small refund is ordinary operational work");
        assertFalse(securityService.canTransitionOrder(large, OrderStatus.CANCELLED, as(staff)),
                "the same person and the same operation, refused on a property of the "
                        + "resource - this is the rule a role check cannot express");
        assertTrue(securityService.canTransitionOrder(large, OrderStatus.CANCELLED, as(admin)),
                "the ceiling applies to staff, not to administrators");
    }

    @Test
    @DisplayName("the ceiling applies to reversing a payment, not to fulfilment")
    void advancingAnOrderIsNotCappedByValue() {
        Long large = persistOrder(owner, OrderStatus.PAID, new BigDecimal("5000.00"));

        assertTrue(securityService.canTransitionOrder(large, OrderStatus.SHIPPED, as(staff)),
                "shipping an expensive order moves no money back and must stay routine");
    }

    @Test
    @DisplayName("cancelling an unpaid order reverses nothing, so the ceiling does not apply")
    void pendingCancellationIsNotAReversal() {
        Long large = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("5000.00"));

        assertTrue(securityService.canTransitionOrder(large, OrderStatus.CANCELLED, as(staff)));
    }

    @Test
    @DisplayName("a customer cannot move an order's status at all")
    void statusTransitionsAreOperationalOnly() {
        Long orderId = persistOrder(owner, OrderStatus.PENDING, new BigDecimal("42.00"));

        assertFalse(securityService.canTransitionOrder(orderId, OrderStatus.PAID, as(owner)),
                "owning an order does not make its customer its fulfiller");
    }

    // ---------------- Account status ----------------

    @Test
    @DisplayName("a disabled account loses access without waiting for its token to expire")
    void accountStatusIsReadFromTheDatabase() {
        assertTrue(securityService.isActive(as(owner)));

        owner.setEnabled(false);
        userRepository.save(owner);

        // The principal is unchanged - it is the same object the token would have
        // produced. Only the row moved, which is the whole point: disabling has to
        // take effect now, not whenever the holder's token happens to lapse.
        assertFalse(securityService.isActive(as(owner)));
    }

    // ---------------- Fixtures ----------------

    private Authentication as(User user) {
        AppUserPrincipal principal = AppUserPrincipal.from(user);
        return UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities());
    }

    private User persistUser(UserRole role) {
        String tag = UUID.randomUUID().toString().substring(0, 8);

        User user = new User();
        user.setUsername("abac-" + tag);
        user.setEmail("abac-" + tag + "@example.test");
        user.setFullName("ABAC Fixture " + tag);
        user.setRole(role);
        user.setAuthProvider(AuthProvider.LOCAL);
        user.setEnabled(true);
        user.setPasswordHash(passwordEncoder.encode("irrelevant-" + tag));

        User saved = userRepository.save(user);
        createdUsers.add(saved.getId());
        return saved;
    }

    private Long persistOrder(User user, OrderStatus status, BigDecimal total) {
        Order order = new Order();
        order.setUser(user);
        order.setStatus(status);
        order.setTotalAmount(total);

        Long id = orderRepository.save(order).getId();
        createdOrders.add(id);
        return id;
    }
}
