package rw.smart.ecommerce.core.user.service;

import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.core.user.dto.ProfileUpdateRequest;
import rw.smart.ecommerce.core.user.dto.UserPatchRequest;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;

import java.util.List;

/** Administrator-facing user management. */
public interface UserService {

    UserResponse create(UserRequest request);

    UserResponse update(Long id, UserRequest request);

    UserResponse findById(Long id);

    List<UserResponse> findAll();

    PageResponse<UserResponse> search(String keyword, Integer page, Integer size, String sortBy, String direction);

    /**
     * Partial update: only the fields present on the request are touched.
     *
     * Preferred over {@link #update(Long, UserRequest)}, which requires the whole
     * account back and therefore forces a read-modify-write that quietly reverts
     * anything changed in between.
     */
    UserResponse patch(Long id, UserPatchRequest request);

    /** The signed-in caller's own account, resolved from their login. */
    UserResponse findByLogin(String login);

    /**
     * The signed-in caller updating their own account. Takes the request without
     * a role field, so no path through this method can grant one.
     */
    UserResponse updateOwnProfile(String login, ProfileUpdateRequest request);

    /** The customer who placed an order. */
    UserResponse findByOrderId(Long orderId);

    void delete(Long id);
}
