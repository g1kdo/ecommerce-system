package rw.smart.ecommerce.core.auth.dto;

import rw.smart.ecommerce.core.user.enums.UserRole;

/**
 * What a successful sign-in returns.
 *
 * {@code expiresInSeconds} is included so a client can schedule a refresh rather
 * than discovering the expiry by being refused mid-action. It is derived from
 * the same configured TTL the token was minted with, so the two cannot drift.
 *
 * The role and the account id are echoed back as a convenience for rendering —
 * they are already inside the token, and a client that trusts these fields over
 * the signed claims has misunderstood what the token is for. Nothing on the
 * server ever reads them back.
 */
public record TokenResponse(

        String accessToken,

        String refreshToken,

        String tokenType,

        long expiresInSeconds,

        Long userId,

        String email,

        UserRole role) {

    public static TokenResponse of(String accessToken, String refreshToken, long expiresInSeconds,
                                   Long userId, String email, UserRole role) {

        return new TokenResponse(accessToken, refreshToken, "Bearer", expiresInSeconds, userId, email, role);
    }
}
