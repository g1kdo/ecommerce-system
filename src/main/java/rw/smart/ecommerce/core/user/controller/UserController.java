package rw.smart.ecommerce.core.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.core.user.dto.ProfileUpdateRequest;
import rw.smart.ecommerce.core.user.dto.UserPatchRequest;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.util.List;

/**
 * Account management. Every operation here is administrative, so the role check
 * is declared once on the class rather than repeated on each method — repeating
 * it invites the omission that makes one endpoint quietly public.
 */
@RestController
@RequestMapping("/api/v1/users")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Users", description = "User account management (admin only)")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @Operation(summary = "Get all users (Admin only)")
    @GetMapping
    public ResponseEntity<StandardResponse<List<UserResponse>>> findAll() {
        List<UserResponse> users = userService.findAll();
        return ResponseEntity.ok(StandardResponse.ok(users.size() + " user(s) retrieved", users));
    }

    @Operation(summary = "Get all users with pagination (Admin only)",
            description = "`keyword` matches full name or e-mail. Sortable by id, username, email, fullName or createdAt.")
    @GetMapping("/search")
    public ResponseEntity<StandardResponse<PageResponse<UserResponse>>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String direction) {

        PageResponse<UserResponse> results = userService.search(keyword, page, size, sortBy, direction);
        return ResponseEntity.ok(StandardResponse.ok("Users retrieved successfully", results));
    }

    @Operation(summary = "Get a single user by id",
            description = "Administrators, or the account holder themselves.")
    // Reading your own account by id is the same disclosure as GET /me, so
    // refusing it would be theatre rather than a boundary. Writing is a
    // different matter and stays administrative - see the PATCH below.
    @PreAuthorize("hasRole('ADMIN') or @securityService.isSelf(#id, authentication)")
    @GetMapping("/{id}")
    public ResponseEntity<StandardResponse<UserResponse>> findById(@PathVariable Long id) {
        return ResponseEntity.ok(StandardResponse.ok("User retrieved successfully", userService.findById(id)));
    }

    @Operation(summary = "Create a user account (Admin only)",
            description = "The password is stored BCrypt-hashed and is never returned by any endpoint.")
    @PostMapping
    public ResponseEntity<StandardResponse<UserResponse>> create(@Valid @RequestBody UserRequest request) {
        UserResponse created = userService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(StandardResponse.created("User created successfully", created));
    }

    @Operation(summary = "Update a user account (Admin only)")
    @PutMapping("/{id}")
    public ResponseEntity<StandardResponse<UserResponse>> update(
            @PathVariable Long id, @Valid @RequestBody UserRequest request) {

        return ResponseEntity.ok(StandardResponse.ok("User updated successfully", userService.update(id, request)));
    }

    // ---------------- Self-service ----------------
    //
    // These two override the class-level ADMIN rule with their own
    // @PreAuthorize. Spring Security takes the most specific annotation and does
    // not combine the two, so a CUSTOMER reaches these and nothing else on this
    // controller. That is exactly the sort of override worth a test rather than
    // a comment, and there is one: UserSelfServiceTest.

    @Operation(summary = "Get my own account",
            description = """
                    The signed-in caller's own profile. This is the only read on this
                    controller that does not require ADMIN - a customer can see themselves
                    and nobody else.""")
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/me")
    public ResponseEntity<StandardResponse<UserResponse>> me(Authentication authentication) {
        UserResponse me = userService.findByLogin(authentication.getName());
        return ResponseEntity.ok(StandardResponse.ok("Account retrieved successfully", me));
    }

    @Operation(summary = "Update my own account",
            description = """
                    Send only the fields you want to change. There is no `role` field on this
                    request at all, so no caller can promote themselves through it.
                    Send `"phone": ""` to remove a stored number.""")
    @PreAuthorize("isAuthenticated()")
    @PatchMapping("/me")
    public ResponseEntity<StandardResponse<UserResponse>> updateMe(
            Authentication authentication, @Valid @RequestBody ProfileUpdateRequest request) {

        UserResponse updated = userService.updateOwnProfile(authentication.getName(), request);
        return ResponseEntity.ok(StandardResponse.ok("Account updated successfully", updated));
    }

    // ---------------- Administration ----------------

    @Operation(summary = "Update some fields of a user account (Admin only)",
            description = """
                    Partial update: send only what changes. Prefer this over PUT, which needs
                    the whole account back and so forces a read-modify-write that can quietly
                    revert a concurrent edit. Send `"phone": ""` to remove a stored number.

                    Administrators only, including for your own account: this request has a
                    `role` field, so allowing self-service here would be a self-promotion
                    endpoint. Use PATCH /me, which has no such field.""")
    @PatchMapping("/{id}")
    public ResponseEntity<StandardResponse<UserResponse>> patch(
            @PathVariable Long id, @Valid @RequestBody UserPatchRequest request) {

        return ResponseEntity.ok(StandardResponse.ok("User updated successfully", userService.patch(id, request)));
    }

    @Operation(summary = "Get the customer who placed an order (Admin only)",
            description = "404 names the order, not the user: every order has a customer, so a miss means the order does not exist.")
    @GetMapping("/by-order/{orderId}")
    public ResponseEntity<StandardResponse<UserResponse>> findByOrder(@PathVariable Long orderId) {
        return ResponseEntity.ok(
                StandardResponse.ok("Customer retrieved successfully", userService.findByOrderId(orderId)));
    }

    @Operation(summary = "Delete a user account (Admin only)",
            description = "Rejected with 409 when the user has existing orders.")
    @DeleteMapping("/{id}")
    public ResponseEntity<StandardResponse<Void>> delete(@PathVariable Long id) {
        userService.delete(id);
        return ResponseEntity.ok(StandardResponse.ok("User deleted successfully", null));
    }
}
