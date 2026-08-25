package rw.smart.ecommerce.security.audit;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * One thing that happened to the security layer: a sign-in, a refusal, a token
 * issued or revoked.
 *
 * Append-only, read by time range and by principal, and of no interest to any
 * join — the same access pattern that put the access log in the document store
 * rather than in PostgreSQL, and for the same reason. Keeping it out of the
 * relational schema also keeps the write amplification of a fast-growing,
 * heavily indexed table away from the tables that serve orders and stock.
 *
 * {@code type} is stored as a String rather than as the enum's ordinal. An
 * ordinal is a promise never to reorder the enum, and the collection outlives
 * any one version of the code that writes to it.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SecurityEvent {

    /** Hex form of the Mongo {@code ObjectId}; null until first insert. */
    private String id;

    private Instant timestamp;

    /** One of {@link SecurityEventType}, by name. */
    private String type;

    /**
     * Whoever the request claimed to be — an e-mail on a failed login, the
     * authenticated subject otherwise. Null for a token so malformed that no
     * subject could be read out of it.
     */
    private String principal;

    /** Null when the event predates authentication, as a failed login does. */
    private String role;

    private String requestPath;
    private String httpMethod;

    /**
     * Taken from {@code X-Forwarded-For} when present, otherwise the socket
     * address. Recorded because a burst of failures from one address is the
     * signal that distinguishes a forgotten password from an attack, and that
     * distinction cannot be made after the fact if the address was never kept.
     */
    private String clientIp;

    private String userAgent;

    /**
     * Why, in a sentence. Never the credential, never the token — an audit log
     * that records the secret is a second copy of the secret.
     */
    private String detail;

    /** {@code SUCCESS} or {@code FAILURE} — kept as a String, see class notes. */
    private String outcome;
}
