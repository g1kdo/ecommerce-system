package rw.smart.ecommerce.security;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.time.TimeProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.mfa.MfaProperties;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The second factor, exercised through the browser chain.
 *
 * The rules being checked are the ones that decide whether a person can get in
 * at all, and each has a failure mode worth naming: a mandatory role that is
 * never challenged, an optional user who is locked out of their own account, a
 * secret persisted before it was confirmed, or a verified flag that survives a
 * sign-out.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("Multi-factor authentication flow")
class MfaFlowTest {

    private static final String PASSWORD = "Fixture!Password9";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MfaProperties mfaProperties;

    private final CodeGenerator codeGenerator = new DefaultCodeGenerator();
    private final TimeProvider timeProvider = new SystemTimeProvider();

    private User customer;
    private User admin;

    @BeforeEach
    void setUp() {
        customer = persistUser(UserRole.CUSTOMER, null);
        admin = persistUser(UserRole.ADMIN, null);
    }

    // ---------------- Who is challenged ----------------

    /**
     * The rule that keeps the shop usable. A customer who has never set up an
     * authenticator must not be locked out of their own order history in order to
     * protect it.
     */
    @Test
    @DisplayName("an unenrolled customer reaches the dashboard, because MFA is optional for them")
    void optionalRoleIsNotChallenged() throws Exception {
        MockHttpSession session = signIn(customer);

        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().isOk());
    }

    /**
     * The rule that makes the feature worth having. An administrator cannot opt
     * out by simply never enrolling.
     */
    @Test
    @DisplayName("an unenrolled admin is sent to enrolment and cannot skip it")
    void mandatoryRoleMustEnrol() throws Exception {
        MockHttpSession session = signIn(admin);

        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/mfa-setup"));
    }

    @Test
    @DisplayName("an enrolled customer is challenged even though their role does not require it")
    void enrolledOptionalUserIsChallenged() throws Exception {
        String secret = enrol(customer);
        MockHttpSession session = signIn(customer);

        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/mfa-verify"));

        // And the correct code lets them through.
        mockMvc.perform(post("/mfa-verify").session(session).with(csrf())
                        .param("code", currentCode(secret)))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().isOk());
    }

    // ---------------- Enrolment ----------------

    /**
     * The secret must not be saved when it is generated.
     *
     * Saving early locks out anyone whose scan failed or who closed the page:
     * they would need a factor they cannot produce in order to sign in and fix it.
     */
    @Test
    @DisplayName("a wrong code during setup enrols nothing")
    void enrolmentRequiresAValidCode() throws Exception {
        MockHttpSession session = signIn(admin);

        // Visiting setup is what generates and holds the pending secret.
        mockMvc.perform(get("/mfa-setup").session(session)).andExpect(status().isOk());

        mockMvc.perform(post("/mfa-setup").session(session).with(csrf())
                        .param("code", "000000"))
                .andExpect(status().isOk());

        assertFalse(userRepository.findById(admin.getId()).orElseThrow().isMfaEnabled(),
                "a rejected code must leave the account unenrolled");
    }

    @Test
    @DisplayName("the pending secret survives a page refresh")
    void setupPageDoesNotRegenerateTheSecret() throws Exception {
        MockHttpSession session = signIn(admin);

        String first = manualSecretFrom(mockMvc.perform(get("/mfa-setup").session(session))
                .andExpect(status().isOk()).andReturn());
        String second = manualSecretFrom(mockMvc.perform(get("/mfa-setup").session(session))
                .andExpect(status().isOk()).andReturn());

        // Minting a new secret on every render would leave the authenticator
        // holding one the server has already forgotten, and every code it
        // produced would be rejected.
        org.junit.jupiter.api.Assertions.assertEquals(first, second,
                "refreshing setup must re-offer the held secret, not mint a new one");
    }

    @Test
    @DisplayName("confirming enrolment saves the secret and admits the session")
    void enrolmentCompletesAndAdmits() throws Exception {
        MockHttpSession session = signIn(admin);

        MvcResult setup = mockMvc.perform(get("/mfa-setup").session(session))
                .andExpect(status().isOk()).andReturn();
        String secret = manualSecretFrom(setup).replace(" ", "");

        mockMvc.perform(post("/mfa-setup").session(session).with(csrf())
                        .param("code", currentCode(secret)))
                .andExpect(status().is3xxRedirection());

        assertTrue(userRepository.findById(admin.getId()).orElseThrow().isMfaEnabled());

        // Not challenged again one request later: possession was just proved.
        mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().isOk());
    }

    // ---------------- Session behaviour ----------------

    /**
     * A deep link must survive the challenge. Returning everyone to the dashboard
     * quietly punishes anyone who used a bookmark.
     */
    @Test
    @DisplayName("verification returns the caller to where they were going")
    void originalDestinationIsRestored() throws Exception {
        String secret = enrol(customer);
        MockHttpSession session = signIn(customer);

        mockMvc.perform(get("/catalog").session(session))
                .andExpect(redirectedUrl("/mfa-verify"));

        mockMvc.perform(post("/mfa-verify").session(session).with(csrf())
                        .param("code", currentCode(secret)))
                .andExpect(redirectedUrl("/catalog"));
    }

    /**
     * The verified flag lives in the session, so signing out has to clear it —
     * otherwise the next person at the same browser inherits a satisfied second
     * factor.
     */
    @Test
    @DisplayName("signing out clears the verified flag")
    void logoutResetsVerification() throws Exception {
        String secret = enrol(customer);
        MockHttpSession session = signIn(customer);

        mockMvc.perform(post("/mfa-verify").session(session).with(csrf())
                        .param("code", currentCode(secret)))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/dashboard").session(session)).andExpect(status().isOk());

        mockMvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(status().is3xxRedirection());

        MockHttpSession fresh = signIn(customer);
        mockMvc.perform(get("/dashboard").session(fresh))
                .andExpect(redirectedUrl("/mfa-verify"));
    }

    /**
     * These are cookie-authenticated forms, which is the one case CSRF protection
     * is actually for. Without the token the post must fail even with a perfectly
     * valid session.
     */
    @Test
    @DisplayName("a verification post without a CSRF token is refused")
    void csrfIsEnforcedOnTheUiChain() throws Exception {
        enrol(customer);
        MockHttpSession session = signIn(customer);

        mockMvc.perform(post("/mfa-verify").session(session).param("code", "123456"))
                .andExpect(status().isForbidden());
    }

    // ---------------- Fixtures ----------------

    private MockHttpSession signIn(User user) throws Exception {
        MvcResult result = mockMvc.perform(formLogin("/login")
                        .user("username", user.getEmail())
                        .password("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        return (MockHttpSession) result.getRequest().getSession(false);
    }

    /** Marks an account as already enrolled, and returns the secret it uses. */
    private String enrol(User user) {
        String secret = "K5ZEIJRWK5ZEIJRWK5ZEIJRWK5ZEIJRW";
        user.setMfaSecret(secret);
        user.setMfaEnabled(true);
        userRepository.save(user);
        return secret;
    }

    /** A code valid for the current time step, exactly as an authenticator would produce. */
    private String currentCode(String secret) throws Exception {
        long timeStep = Math.floorDiv(timeProvider.getTime(), mfaProperties.getPeriod());
        return codeGenerator.generate(secret, timeStep);
    }

    /**
     * Reads the typeable secret off the rendered setup page.
     *
     * Taken from the HTML rather than from the session so the test observes what
     * the user is actually shown — a page that displayed a different secret from
     * the one held server-side would pass a session-based check and fail every
     * real enrolment.
     */
    private String manualSecretFrom(MvcResult result) throws Exception {
        String html = result.getResponse().getContentAsString();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("<p class=\"mono-secret\">([^<]+)</p>")
                .matcher(html);

        assertTrue(matcher.find(), "the setup page must render the secret in typeable form");
        return matcher.group(1).trim();
    }

    private User persistUser(UserRole role, String mfaSecret) {
        String tag = UUID.randomUUID().toString().substring(0, 8);

        User user = new User();
        user.setUsername("mfa-" + tag);
        user.setEmail("mfa-" + tag + "@example.test");
        user.setFullName("MFA Fixture " + tag);
        user.setRole(role);
        user.setAuthProvider(AuthProvider.LOCAL);
        user.setEnabled(true);
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        user.setMfaSecret(mfaSecret);
        user.setMfaEnabled(mfaSecret != null);

        return userRepository.save(user);
    }
}
