package rw.smart.ecommerce.security.oauth2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.security.audit.SecurityEventPublisher;
import rw.smart.ecommerce.security.audit.SecurityEventType;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

/**
 * Turns a provider's claims into a row in the {@code users} table.
 *
 * <h2>Why this is a component and not a method on one of the user services</h2>
 *
 * Google is reached over OpenID Connect, and Spring Security routes OIDC through
 * {@code OidcUserService} and plain OAuth2 through {@code OAuth2UserService} —
 * two separate extension points that both have to end at the same local account.
 * Duplicating the mapping across them is how the two would eventually disagree
 * about what "linking an account" means, and only one of the copies would get
 * the fix.
 *
 * <h2>Three cases, and why linking is one of them</h2>
 *
 * <ol>
 *   <li><b>No such e-mail</b> — a new CUSTOMER account is created.</li>
 *   <li><b>The e-mail exists and is already a provider account</b> — reused.</li>
 *   <li><b>The e-mail exists as a local, password account</b> — linked.</li>
 * </ol>
 *
 * The third is the one worth being deliberate about. Refusing it would tell
 * anyone who tried that the address is registered, which is the account
 * enumeration the login form is careful to avoid. Creating a second row would
 * leave one person with two accounts and their order history split between them.
 * Linking is the only option that neither leaks nor forks — and it is safe here
 * precisely because the provider has verified the address, which is checked
 * before any of this is reached.
 *
 * <h2>Roles</h2>
 *
 * A newly created account is always {@code CUSTOMER}. Self-registration that
 * could produce a privileged account is privilege escalation with extra steps.
 * An existing account keeps whatever role it has: linking is an authentication
 * change, not an authorization one.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2AccountMapper {

    /** Standard OpenID Connect claim names; Google uses these for both flows. */
    private static final String CLAIM_SUBJECT = "sub";
    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_EMAIL_VERIFIED = "email_verified";
    private static final String CLAIM_NAME = "name";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final SecurityEventPublisher securityEvents;

    /**
     * Resolves the provider's claims to this application's own principal.
     *
     * @throws OAuth2AuthenticationException when the claims are unusable, the
     *         address is unverified, or the account is disabled
     */
    @Transactional
    public AppUserPrincipal resolve(String registrationId, Map<String, Object> claims) {
        String email = asString(claims.get(CLAIM_EMAIL));
        String subject = asString(claims.get(CLAIM_SUBJECT));

        if (email == null || subject == null) {
            throw failure("missing_attributes",
                    "The provider returned no e-mail address or subject identifier.");
        }

        // The e-mail is the join key between a provider identity and a local row.
        // An unverified one is a claim, not a fact, and honouring it would let
        // anyone who can register an unverified address with the provider take
        // over the local account that already holds it.
        if (!isVerified(claims.get(CLAIM_EMAIL_VERIFIED))) {
            securityEvents.recordFromContext(SecurityEventType.OAUTH2_LOGIN_FAILURE, email, null,
                    "Provider reported the e-mail address as unverified");
            throw failure("email_not_verified", "The provider has not verified this e-mail address.");
        }

        User user = userRepository.findByEmailIgnoreCase(email)
                .map(existing -> link(existing, subject, registrationId))
                .orElseGet(() -> create(email, subject, asString(claims.get(CLAIM_NAME))));

        if (!user.isEnabled()) {
            securityEvents.recordFromContext(SecurityEventType.OAUTH2_LOGIN_FAILURE, email, null,
                    "Account is disabled");
            throw failure("account_disabled", "This account has been disabled.");
        }

        return AppUserPrincipal.from(user);
    }

    /**
     * {@code email_verified} arrives as a boolean over OIDC and, from some
     * providers, as the string {@code "true"} over plain OAuth2.
     *
     * Accepting both is not laxness — it is the difference between reading the
     * claim and silently treating every verified address as unverified, which
     * would make provider sign-in impossible rather than insecure. Anything else,
     * including absent, is false.
     */
    private boolean isVerified(Object claim) {
        return Boolean.TRUE.equals(claim) || "true".equalsIgnoreCase(String.valueOf(claim));
    }

    /**
     * Records the provider on an account that already exists.
     *
     * A local account being linked keeps its password: the owner chose it, and
     * removing it here would silently take away a sign-in method because they
     * once used the provider button. Both remain valid.
     */
    private User link(User existing, String subject, String registrationId) {
        boolean alreadyLinked = existing.getAuthProvider() == AuthProvider.GOOGLE
                && subject.equals(existing.getProviderId());

        if (alreadyLinked) return existing;

        AuthProvider previous = existing.getAuthProvider();
        existing.setAuthProvider(AuthProvider.GOOGLE);
        existing.setProviderId(subject);
        userRepository.save(existing);

        securityEvents.recordFromContext(SecurityEventType.OAUTH2_ACCOUNT_LINKED,
                existing.getEmail(), existing.getRole().name(),
                "Linked an existing %s account to %s".formatted(previous, registrationId));

        log.info("Linked existing account {} to {}", existing.getEmail(), registrationId);
        return existing;
    }

    private User create(String email, String subject, String fullName) {
        User user = new User();
        user.setEmail(email);
        user.setUsername(uniqueUsernameFrom(email));
        user.setFullName(fullName == null || fullName.isBlank() ? email : fullName);
        user.setRole(UserRole.CUSTOMER);
        user.setAuthProvider(AuthProvider.GOOGLE);
        user.setProviderId(subject);
        user.setEnabled(true);
        user.setPasswordHash(unusablePasswordHash());

        User saved = userRepository.save(user);

        securityEvents.recordFromContext(SecurityEventType.OAUTH2_ACCOUNT_CREATED,
                email, UserRole.CUSTOMER.name(), "Created from a provider sign-in");

        log.info("Created account {} from a provider sign-in", email);
        return saved;
    }

    /**
     * A password nobody knows, for a column that cannot be null.
     *
     * The obvious alternatives are both wrong. Making the column nullable is a
     * schema change that would then have to be handled at every read. Writing a
     * fixed placeholder gives every provider account in the system the same
     * password, and a shared known password is worse than no password at all.
     *
     * Thirty-two random bytes, BCrypt-hashed and immediately discarded, means no
     * input produces this hash. If the owner later wants a password they go
     * through a reset, which is the correct path anyway.
     */
    private String unusablePasswordHash() {
        byte[] entropy = new byte[32];
        RANDOM.nextBytes(entropy);
        return passwordEncoder.encode(Base64.getEncoder().encodeToString(entropy));
    }

    /**
     * Derives a username from the local part of the address, then makes it
     * unique.
     *
     * The column carries a unique constraint, so a collision would otherwise
     * surface as a constraint violation during a sign-in the user did nothing
     * wrong in. The suffix is short and only added when needed.
     */
    private String uniqueUsernameFrom(String email) {
        String base = email.substring(0, email.indexOf('@'))
                .replaceAll("[^A-Za-z0-9._-]", "")
                .toLowerCase();

        if (base.length() < 3) base = "user" + base;
        if (base.length() > 40) base = base.substring(0, 40);

        String candidate = base;
        int suffix = 1;
        while (userRepository.existsByUsernameIgnoreCase(candidate)) {
            candidate = base + suffix++;
        }
        return candidate;
    }

    private String asString(Object attribute) {
        return attribute == null ? null : attribute.toString();
    }

    private OAuth2AuthenticationException failure(String code, String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(code, description, null), description);
    }
}
