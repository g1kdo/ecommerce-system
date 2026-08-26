package rw.smart.ecommerce.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.oauth2.OAuth2AccountMapper;
import rw.smart.ecommerce.security.oauth2.OidcUserPrincipal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Google sign-in, at the two points where it actually broke.
 *
 * Google requests the {@code openid} scope, which makes the flow OpenID Connect.
 * Spring Security then consults {@code oidcUserService} and ignores
 * {@code userService} entirely — so registering only the latter left the default
 * {@code OidcUserService} in place, no local account was ever resolved, and the
 * success handler was handed a {@code DefaultOidcUser} it could do nothing with.
 *
 * The second failure followed from the first: the login filter writes the
 * authentication to the session <em>before</em> the success handler runs, so a
 * rejected principal left a browser signed in as something no page could read.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("Google OpenID Connect account mapping")
class OidcPrincipalMappingTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OAuth2AccountMapper accountMapper;

    @Autowired
    private UserRepository userRepository;

    // ---------------- The mapping ----------------

    @Test
    @DisplayName("an unknown verified Google address creates a CUSTOMER")
    void unknownAddressCreatesCustomer() {
        String email = "oidc-new-" + tag() + "@example.test";

        AppUserPrincipal principal = accountMapper.resolve("google", claims(email, true));

        assertNotNull(principal.getId());
        assertEquals(email, principal.getEmail());
        // Never anything else: self-registration that could produce a privileged
        // account is privilege escalation with extra steps.
        assertEquals(UserRole.CUSTOMER, principal.getRole());

        User saved = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        assertEquals(AuthProvider.GOOGLE, saved.getAuthProvider());
    }

    @Test
    @DisplayName("an existing local account is linked, not duplicated, and keeps its role")
    void existingLocalAccountIsLinked() {
        User existing = persistLocalUser(UserRole.STAFF);

        AppUserPrincipal principal = accountMapper.resolve("google", claims(existing.getEmail(), true));

        assertEquals(existing.getId(), principal.getId(), "linking must reuse the row, not create a second one");
        // Linking is an authentication change, not an authorization one.
        assertEquals(UserRole.STAFF, principal.getRole());

        User reloaded = userRepository.findById(existing.getId()).orElseThrow();
        assertEquals(AuthProvider.GOOGLE, reloaded.getAuthProvider());
        assertNotNull(reloaded.getPasswordHash(), "a linked account keeps its password as a second way in");
    }

    /**
     * The address is the join key between a Google identity and a local row. An
     * unverified one is a claim, not a fact — honouring it would let anyone who
     * can register that address with a provider take over the account holding it.
     */
    @Test
    @DisplayName("an unverified address is refused")
    void unverifiedAddressIsRefused() {
        String email = "oidc-unverified-" + tag() + "@example.test";

        assertThrows(Exception.class, () -> accountMapper.resolve("google", claims(email, false)));
        assertTrue(userRepository.findByEmailIgnoreCase(email).isEmpty(),
                "a refused sign-in must not leave an account behind");
    }

    @Test
    @DisplayName("email_verified is honoured whether it arrives as a boolean or a string")
    void verifiedFlagAcceptsBothShapes() {
        // OIDC sends a boolean; some plain-OAuth2 providers send "true". Reading
        // only one shape would treat every verified address as unverified and
        // make provider sign-in impossible.
        String email = "oidc-strflag-" + tag() + "@example.test";

        AppUserPrincipal principal = accountMapper.resolve("google", Map.of(
                "sub", UUID.randomUUID().toString(),
                "email", email,
                "email_verified", "true",
                "name", "String Flag"));

        assertEquals(email, principal.getEmail());
    }

    // ---------------- The session it leaves behind ----------------

    /**
     * The wrapper implements {@code OidcUser} for the login filter and carries the
     * application's own principal for everything after it.
     */
    @Test
    @DisplayName("the OIDC wrapper exposes the local account, not the provider's view of it")
    void wrapperCarriesTheLocalPrincipal() {
        String email = "oidc-wrap-" + tag() + "@example.test";
        AppUserPrincipal principal = accountMapper.resolve("google", claims(email, true));

        OidcUserPrincipal wrapper = new OidcUserPrincipal(principal, defaultOidcUser(email));

        assertEquals(principal.getId(), wrapper.delegate().getId());
        assertEquals(email, wrapper.getName(), "getName must be the local e-mail on every chain");
        assertTrue(wrapper.getAuthorities().stream()
                        .anyMatch(a -> a.getAuthority().equals("ROLE_CUSTOMER")),
                "authorities come from the local account, never from the provider");
    }

    /**
     * The bug that produced the stack trace: a provider principal left in the
     * session sailed past the MFA filter, and then every page reading
     * {@code @AuthenticationPrincipal AppUserPrincipal} received null.
     *
     * It must now be refused rather than waved through.
     */
    @Test
    @DisplayName("a foreign principal in the session is rejected, not waved past MFA")
    void foreignPrincipalIsRefusedOnProtectedPaths() throws Exception {
        MockHttpSession session = sessionHolding(defaultOidcUser("stranger-" + tag() + "@example.test"));

        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?error=session"));
    }

    @Test
    @DisplayName("the same foreign principal is refused on every protected path")
    void foreignPrincipalIsRefusedOnCatalogToo() throws Exception {
        MockHttpSession session = sessionHolding(defaultOidcUser("stranger2-" + tag() + "@example.test"));

        mockMvc.perform(get("/catalog").session(session))
                .andExpect(redirectedUrl("/login?error=session"));
    }

    // ---------------- Fixtures ----------------

    /** A session whose stored authentication carries a principal this app cannot read. */
    private MockHttpSession sessionHolding(OidcUser principal) {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));

        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);

        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        return session;
    }

    private OidcUser defaultOidcUser(String email) {
        OidcIdToken idToken = new OidcIdToken(
                "token-value",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("sub", UUID.randomUUID().toString(), "email", email));

        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken, "sub");
    }

    private Map<String, Object> claims(String email, boolean verified) {
        return Map.of(
                "sub", UUID.randomUUID().toString(),
                "email", email,
                "email_verified", verified,
                "name", "OIDC Fixture");
    }

    private User persistLocalUser(UserRole role) {
        String tag = tag();

        User user = new User();
        user.setUsername("oidc-" + tag);
        user.setEmail("oidc-" + tag + "@example.test");
        user.setFullName("OIDC Fixture " + tag);
        user.setRole(role);
        user.setAuthProvider(AuthProvider.LOCAL);
        user.setEnabled(true);
        user.setPasswordHash("{bcrypt}$2a$10$abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ012");

        return userRepository.save(user);
    }

    private String tag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
