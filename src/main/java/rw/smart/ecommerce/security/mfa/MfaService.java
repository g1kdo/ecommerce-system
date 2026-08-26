package rw.smart.ecommerce.security.mfa;

/** Enrolment and verification of the time-based second factor. */
public interface MfaService {

    /** True when this account has a confirmed secret and must present a code. */
    boolean isEnrolled(Long userId);

    /** A fresh, unsaved secret for an enrolment about to be offered. */
    String generateSecret();

    /**
     * The QR image for a secret, as a {@code data:} URI ready for an
     * {@code <img src>}.
     *
     * A data URI rather than a second endpoint serving the PNG: an image URL
     * carrying an un-enrolled TOTP secret would sit in browser history and in
     * every access log between here and the client, which is not where a
     * shared secret belongs.
     */
    String qrCodeDataUri(String secret, String accountEmail);

    /** The same secret in the grouped form a user can type in if the scan fails. */
    String formatForManualEntry(String secret);

    /** Checks a code against a secret, tolerating the configured clock drift. */
    boolean verifyCode(String secret, String code);

    /**
     * Confirms an enrolment: verifies the first code against the pending secret
     * and, only then, persists it.
     *
     * @return true when the code was right and the secret was saved
     */
    boolean confirmEnrolment(Long userId, String pendingSecret, String code);

    /** Verifies a code against the secret already stored for this account. */
    boolean verifyEnrolledCode(Long userId, String code);
}
