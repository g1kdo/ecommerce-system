package rw.smart.ecommerce.core.user.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;

import java.time.LocalDateTime;

/**
 * Account holder. The role decides which half of the API a caller may use —
 * {@code ADMIN} for management endpoints, {@code CUSTOMER} for the catalogue.
 *
 * Column names are declared explicitly rather than left to the naming strategy so
 * the mapping stays identical to docs/sql/schema.sql.
 */
@Entity
@Table(name = "users", uniqueConstraints = {
        @UniqueConstraint(name = "uk_users_username", columnNames = "username"),
        @UniqueConstraint(name = "uk_users_email", columnNames = "email")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long id;

    @Column(name = "username", nullable = false, length = 50)
    private String username;

    @Column(name = "email", nullable = false, length = 120)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "full_name", nullable = false, length = 120)
    private String fullName;

    @Column(name = "phone", length = 20)
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private UserRole role;

    /**
     * Which identity provider vouches for this account.
     *
     * A {@code GOOGLE} row still carries a password hash — the column is NOT
     * NULL — but it is a random value nobody holds the input to, so there is no
     * password to sign in with. This field is what tells the difference between
     * "has no usable password" and "forgot their password".
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "auth_provider", nullable = false, length = 20)
    private AuthProvider authProvider;

    /** The provider's own subject identifier; null for local accounts. */
    @Column(name = "provider_id", length = 120)
    private String providerId;

    /**
     * Disabling an account is the reversible alternative to deleting it, which
     * the delete endpoint refuses anyway once the user has orders. Read as an
     * ABAC attribute on every authorization decision, not only at login.
     */
    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    /**
     * The shared secret behind this account's time-based second factor.
     *
     * Base32, and written only once the owner has proved they can produce a code
     * from it — see {@code MfaServiceImpl.confirmEnrolment} for why saving it any
     * earlier locks people out. Null for an account that has never enrolled.
     *
     * Stored in plain text, necessarily: unlike a password it has to be readable
     * to verify a code, so hashing it would make it useless. That makes this
     * column worth the same care as the password hashes beside it — anyone who
     * can read the table can mint codes.
     */
    @Column(name = "mfa_secret", length = 64)
    private String mfaSecret;

    /**
     * Separate from {@link #mfaSecret} being non-null on purpose. It is the flag
     * that says enrolment was <em>completed</em>, so a half-finished setup leaves
     * a secret nobody is challenged against rather than a factor the owner
     * cannot satisfy.
     */
    // columnDefinition carries the DEFAULT, and it is load-bearing rather than
    // decorative. A Java field initialiser only applies to rows this application
    // inserts; Hibernate's ddl-auto=update would add a NOT NULL column with no
    // default to a table that already has rows, and PostgreSQL rejects that
    // outright - "column mfa_enabled contains null values" at startup. The
    // default is what lets an existing database take this column.
    @Column(name = "mfa_enabled", nullable = false, columnDefinition = "boolean not null default false")
    private boolean mfaEnabled = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (role == null) role = UserRole.CUSTOMER;
        if (authProvider == null) authProvider = AuthProvider.LOCAL;
    }
}
