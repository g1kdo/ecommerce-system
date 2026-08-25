package rw.smart.ecommerce.core.auth.dto;

import jakarta.validation.constraints.NotBlank;

/** The refresh token being exchanged for a new access token. */
public record RefreshRequest(

        @NotBlank(message = "Refresh token is required")
        String refreshToken) {
}
