package rw.smart.ecommerce.security.oauth2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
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
 * Maps a Google account onto a row in the {@code users} table.
 *
 * Everything downstream of authentication — the ABAC rules, the order
 * repository, the audit trail — works with an internal account id. A Google
 * subject identifier is not one, so the provider's answer has to become a local
 * user before it can mean anything, and this is where that happens.
 *
 * <h2>Three cases, and why linking is one of them</h2>
 *
 * <ol>
 *   <li><b>No such e-mail</b> — a new CUSTOMER account is created.</li>
 *   <li><b>The e-mail exists and is already a Google account</b> — reused.</li>
 *   <li><b>The e-mail exists as a local, password account</b> — linked.</li>
 * </ol>
 *
 * The third case is the one worth being deliberate about. Refusing it would tell
 * anyone who tried that the address is registered, which is the account
 * enumeration the login form is careful to avoid. Creating a second row would
 * leave one person with two accounts and their order history split between them.
 * Linking is the only option that neither leaks nor forks — and it is safe here
 * precisely because Google has verified the address, which is checked below
 * before any of this is reached.
 *
 * <h2>Roles</h2>
 *
 * A newly created account is always {@code CUSTOMER}, never anything else.
 * Self-registration that could produce a privileged account is privilege
 * escalation with extra steps. An existing account keeps whatever role it has:
 * linking is an authentication change, not an authorization one.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    /** Google's own claim names. */
    private static final String ATTRIBUTE_SUBJECT = "sub";
    private static final String ATTRIBUTE_EMAIL = "email";
    private static final String ATTRIBUTE_EMAIL_VERIFIED = "email_verified";
    private static final String ATTRIBUTE_NAME = "name";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final SecurityEventPublisher securityEvents;

    @Override
    @Transactional
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oauthUser = delegate.loadUser(userRequest);
        Map<String, Object> attributes = oauthUser.getAttributes();

        String registrationId = userRequest.getClientRegistration().getRegistrationId();
        String email = asString(attributes.get(ATTRIBUTE_EMAIL));
        String subject = asString(attributes.get(ATTRIBUTE_SUBJECT));

        if (email == null || subject == null) {
            throw failure("missing_attributes",
                    "The provider returned no e-mail address or subject identifier.");
        }

        // The e-mail is the join key between a Google identity and a local row.
        // An unverified one is a claim, not a fact, and honouring it would let
        // anyone who can register an unverified address with the provider take
        // over the local account that already holds it.
        if (!Boolean.TRUE.equals(attributes.get(ATTRIBUTE_EMAIL_VERIFIED))) {
            securityEvents.recordFromContext(SecurityEventType.OAUTH2_LOGIN_FAILURE, email, null,
                    "Provider reported the e-mail address as unverified");
            throw failure("email_not_verified",
                    "The provider has not verified this e-mail address.");
        }

        User user = userRepository.findByEmailIgnoreCase(email)
                .map(existing -> link(existing, subject, registrationId))
                .orElseGet(() -> create(email, subject, asString(attributes.get(ATTRIBUTE_NAME))));

        if (!user.isEnabled()) {
            securityEvents.recordFromContext(SecurityEventType.OAUTH2_LOGIN_FAILURE, email, null,
                    "Account is disabled");
            throw failure("account_disabled", "This account has been disabled.");
        }

        // The principal is the same type the rest of the application expects, so
        // an ownership rule cannot tell a Google session from a password one -
        // which is the point. The raw attributes ride along for the success
        // handler and nothing else.
        return new OAuth2UserPrincipal(AppUserPrincipal.from(user), attributes);
    }

    /**
     * Records the provider on an account that already exists.
     *
     * A local account being linked keeps its password: the owner chose it, and
     * removing it here would silently take away a sign-in method because they
     * once used the Google button. Both remain valid.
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
                email, UserRole.CUSTOMER.name(), "Created from a Google sign-in");

        log.info("Created account {} from a Google sign-in", email);
        return saved;
    }

    /**
     * A password nobody knows, for a column that cannot be null.
     *
     * The obvious alternatives are both wrong. Making the column nullable is a
     * schema change that would then have to be handled at every read. Writing a
     * fixed placeholder gives every OAuth2 account in the system the same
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
