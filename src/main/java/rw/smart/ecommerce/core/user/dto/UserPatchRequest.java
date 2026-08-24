package rw.smart.ecommerce.core.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import rw.smart.ecommerce.core.user.enums.UserRole;

/**
 * A partial account update: send only the fields you want to change.
 *
 * Every field is optional, which is the whole point — {@code PUT} on
 * {@link UserRequest} demands the entire account back, so a client changing one
 * phone number has to read the user first, resend six fields, and hope nothing
 * changed in between. That read-modify-write is also how a concurrent edit gets
 * silently reverted.
 *
 * <h4>What null means, and how to clear a field</h4>
 *
 * Null means "leave this alone". It cannot also mean "clear this", because a
 * record cannot distinguish an absent JSON field from one explicitly set to
 * {@code null} — both arrive as null, and the alternative is a wrapper type
 * around every field or a raw {@code Map} that gives up validation entirely.
 *
 * So the only nullable column, {@code phone}, is cleared by sending an empty
 * string. Its pattern allows {@code ""} for exactly that reason. Every other
 * field is {@code NOT NULL} in the schema and has nothing to clear to.
 *
 * <h4>Validation</h4>
 *
 * There is no {@code @NotBlank} anywhere here. Bean Validation skips null
 * values, so the constraints below apply only to the fields actually sent — the
 * same annotations that would reject a two-character username on a full update
 * still reject it here, and stay silent about the five fields that were omitted.
 */
public record UserPatchRequest(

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
        String phone,

        /**
         * Administrator-only. The self-service endpoint takes
         * {@link ProfileUpdateRequest}, which has no role field at all — a
         * customer must not be able to promote themselves, and leaving the field
         * out entirely is a stronger guarantee than remembering to check it.
         */
        UserRole role) {

    /** True when the request would change nothing at all. */
    public boolean isEmpty() {
        return username == null && email == null && password == null
                && fullName == null && phone == null && role == null;
    }
}
