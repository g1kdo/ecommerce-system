package rw.smart.ecommerce.core.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * What an account holder may change about themselves.
 *
 * This is {@link UserPatchRequest} minus {@code role}, and the omission is the
 * only reason it exists as a separate type. Reusing the admin record and
 * checking "is the caller allowed to set role?" in the service would work right
 * up to the day someone adds a second self-service path and forgets the check.
 * A field that is not in the record cannot be set by any caller, through any
 * path, however the service is later refactored — privilege escalation becomes a
 * compile error rather than a code review.
 *
 * The same null-means-unchanged rule applies as on {@link UserPatchRequest}, and
 * {@code phone} is likewise cleared by sending an empty string.
 *
 * <h4>On changing a password here</h4>
 *
 * There is no "current password" field, and for once that is not a gap. The API
 * is stateless HTTP Basic, so this very request carried the caller's password in
 * its own {@code Authorization} header and it was verified before this object
 * existed. Asking for it again in the body would be asking a caller to prove
 * something they have just proved.
 *
 * That reasoning is worth revisiting the moment a session or token is introduced,
 * because then a stolen token would be enough to change a password — which is
 * exactly when the confirmation field starts earning its place.
 */
public record ProfileUpdateRequest(

        @Size(min = 3, max = 50, message = "Username must be between 3 and 50 characters")
        String username,

        @Email(message = "Invalid email format (e.g. example@gmail.com)")
        @Size(max = 120, message = "Email must not exceed 120 characters")
        String email,

        @Size(min = 8, max = 72, message = "Password must be at least 8 characters")
        String password,

        @Size(min = 1, max = 120, message = "Full name must not exceed 120 characters")
        String fullName,

        /** Send {@code ""} to remove a stored number. */
        @Pattern(regexp = "^$|^\\+?[0-9 .-]{7,20}$", message = "Invalid phone number")
        String phone) {

    /** Widened to the administrator's shape, with no role — never a promotion. */
    public UserPatchRequest asPatch() {
        return new UserPatchRequest(username, email, password, fullName, phone, null);
    }
}
