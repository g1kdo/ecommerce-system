package rw.smart.ecommerce.core.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Credentials submitted to the token endpoint.
 *
 * The field is {@code login}, not {@code email}, because
 * {@code AppUserDetailsService} accepts either an e-mail address or a username
 * and naming it after only one of them would misdescribe what it takes.
 *
 * There is no {@code @Email} constraint for the same reason, and no minimum
 * length on the password: rejecting a short password here would tell an attacker
 * that the stored one is longer than what they tried, and the endpoint's job is
 * to verify a credential, not to grade it.
 */
public record LoginRequest(

        @NotBlank(message = "E-mail or username is required")
        @Size(max = 120, message = "Login must not exceed 120 characters")
        String login,

        @NotBlank(message = "Password is required")
        @Size(max = 72, message = "Password must not exceed 72 characters")
        String password) {
}
