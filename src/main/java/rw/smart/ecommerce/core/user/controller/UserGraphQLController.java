package rw.smart.ecommerce.core.user.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import rw.smart.ecommerce.core.user.dto.ProfileUpdateRequest;
import rw.smart.ecommerce.core.user.dto.UserPatchRequest;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.utils.response.PageResponse;

import java.util.List;

/** GraphQL entry points for user administration. */
@Controller
@RequiredArgsConstructor
public class UserGraphQLController {

    private final UserService userService;

    @PreAuthorize("hasRole('ADMIN')")
    @QueryMapping
    public List<UserResponse> users() {
        return userService.findAll();
    }

    @PreAuthorize("hasRole('ADMIN')")
    @QueryMapping
    public UserResponse user(@Argument Long id) {
        return userService.findById(id);
    }

    /**
     * Paginated, keyword-filtered search. The keyword matches username, e-mail or
     * full name — see {@code UserServiceImpl.search}, which builds it as a Query
     * by Example probe.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @QueryMapping
    public PageResponse<UserResponse> searchUsers(@Argument String keyword,
                                                  @Argument Integer page,
                                                  @Argument Integer size,
                                                  @Argument String sortBy,
                                                  @Argument String direction) {

        return userService.search(keyword, page, size, sortBy, direction);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @MutationMapping
    public UserResponse createUser(@Argument @Valid UserRequest input) {
        return userService.create(input);
    }

    /**
     * The only user query here that is not ADMIN.
     *
     * GraphQL has no URL rules to fall back on, so "authenticated, and you get
     * yourself" has to be stated on the method. The caller cannot pass an id:
     * the account is resolved from the principal, which is what makes it
     * impossible to ask for somebody else's.
     */
    @PreAuthorize("isAuthenticated()")
    @QueryMapping
    public UserResponse me(Authentication authentication) {
        return userService.findByLogin(authentication.getName());
    }

    @PreAuthorize("hasRole('ADMIN')")
    @QueryMapping
    public UserResponse userByOrder(@Argument Long orderId) {
        return userService.findByOrderId(orderId);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @MutationMapping
    public UserResponse patchUser(@Argument Long id, @Argument @Valid UserPatchRequest input) {
        return userService.patch(id, input);
    }

    @PreAuthorize("isAuthenticated()")
    @MutationMapping
    public UserResponse updateMyProfile(Authentication authentication,
                                        @Argument @Valid ProfileUpdateRequest input) {

        return userService.updateOwnProfile(authentication.getName(), input);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @MutationMapping
    public boolean deleteUser(@Argument Long id) {
        userService.delete(id);
        return true;
    }
}
