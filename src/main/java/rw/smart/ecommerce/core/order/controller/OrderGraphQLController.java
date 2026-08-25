package rw.smart.ecommerce.core.order.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import rw.smart.ecommerce.core.order.dto.OrderRequest;
import rw.smart.ecommerce.core.order.dto.OrderResponse;
import rw.smart.ecommerce.core.order.enums.OrderStatus;
import rw.smart.ecommerce.core.order.service.OrderService;
import rw.smart.ecommerce.utils.response.PageResponse;

import java.util.List;

/**
 * GraphQL entry points for orders — the operation that benefits most from one
 * round trip: a client fetches an order with its items and each item's product
 * in a single request.
 */
@Controller
@RequiredArgsConstructor
public class OrderGraphQLController {

    private final OrderService orderService;

    /*
     * These two queries carry their own authorisation and must keep it.
     *
     * The URL rules in SecurityConfig protect /api/v1/orders/**, but GraphQL is a
     * single POST to /graphql that has to stay open for the public catalogue
     * queries — so no path rule can distinguish "list categories" from "read a
     * stranger's order history". Authorisation for GraphQL lives here or nowhere,
     * and leaving it off made order history world-readable while the equivalent
     * REST endpoint correctly answered 401.
     */

    /*
     * isAuthenticated() was the Phase 3 rule and it is not enough. It answers
     * "is this somebody" when the question is "is this their order" — any
     * signed-in customer could pass a stranger's userId and read their whole
     * history. The ABAC rules below are the same ones the REST controller
     * applies, called from the same bean, so the two surfaces cannot drift
     * apart.
     */

    @PreAuthorize("isAuthenticated() and @securityService.canReadHistoryOf(#userId, authentication)")
    @QueryMapping
    public List<OrderResponse> ordersByUser(@Argument Long userId) {
        return orderService.findByUser(userId);
    }

    @PreAuthorize("isAuthenticated() and @securityService.canViewOrder(#id, authentication)")
    @QueryMapping
    public OrderResponse order(@Argument Long id) {
        return orderService.findById(id);
    }

    /**
     * The paginated history. Prefer it over {@code ordersByUser}, which returns a
     * customer's entire history in one response and has no upper bound.
     */
    @PreAuthorize("isAuthenticated() and @securityService.canReadHistoryOf(#userId, authentication)")
    @QueryMapping
    public PageResponse<OrderResponse> orderHistory(@Argument Long userId,
                                                    @Argument OrderStatus status,
                                                    @Argument Integer page,
                                                    @Argument Integer size,
                                                    @Argument String sortBy,
                                                    @Argument String direction) {

        return orderService.findByUser(userId, status, page, size, sortBy, direction);
    }

    /** Every order, for oversight. Matches GET /api/v1/orders/all. */
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @QueryMapping
    public PageResponse<OrderResponse> orders(@Argument OrderStatus status,
                                              @Argument Integer page,
                                              @Argument Integer size,
                                              @Argument String sortBy,
                                              @Argument String direction) {

        return orderService.findAll(status, page, size, sortBy, direction);
    }

    @PreAuthorize("isAuthenticated() and @securityService.isActive(authentication) "
            + "and @securityService.canPlaceOrderFor(#input.userId(), authentication)")
    @MutationMapping
    public OrderResponse placeOrder(@Argument @Valid OrderRequest input) {
        return orderService.placeOrder(input);
    }

    @PreAuthorize("isAuthenticated() and @securityService.canTransitionOrder(#id, #status, authentication)")
    @MutationMapping
    public OrderResponse updateOrderStatus(@Argument Long id, @Argument OrderStatus status) {
        return orderService.updateStatus(id, status);
    }
}
