package rw.smart.ecommerce.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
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

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * How a signed-in browser reaches the JSON API.
 *
 * This is the seam the dashboard sits on, and it is easy to get wrong in a way
 * that only shows up in a browser: the UI chain authenticates with a session,
 * the API chain is stateless, and a stateless chain installs a
 * {@code NullSecurityContextRepository} — it never looks at the session at all.
 * A page that sent only its cookie would be refused by every endpoint it
 * offered, which is exactly what happened before these tests existed.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("Browser session reaching the stateless API")
class WebUiApiAccessTest {

    private static final String PASSWORD = "Fixture!Password9";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User customer;

    @BeforeEach
    void setUp() {
        customer = persistUser(UserRole.CUSTOMER);
    }

    /**
     * The deliberate refusal, asserted so nobody "fixes" it later.
     *
     * Teaching the API chain to read the session would make this pass and open a
     * CSRF hole at the same time: that chain has CSRF disabled precisely because
     * it has no cookie credential, and accepting one would let any origin drive
     * a signed-in user's browser against it.
     */
    @Test
    @DisplayName("a session cookie alone is refused by the API, and must stay refused")
    void sessionCookieDoesNotAuthenticateTheApi() throws Exception {
        MockHttpSession session = signIn(customer);

        mockMvc.perform(get("/api/v1/users/me").session(session))
                .andExpect(status().isUnauthorized());
    }

    /**
     * The fix: the dashboard hands the page a bearer token, and that token is
     * what the probe buttons use.
     */
    @Test
    @DisplayName("the dashboard supplies a bearer token the API accepts")
    void dashboardSuppliesAWorkingToken() throws Exception {
        MockHttpSession session = signIn(customer);

        MvcResult dashboard = mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn();

        String token = tokenFrom(dashboard);

        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(customer.getEmail()));
    }

    /**
     * The token carries the caller's own role, so the rules that refuse them
     * still refuse them. A page-supplied token must not be a privilege upgrade.
     */
    @Test
    @DisplayName("the supplied token does not escalate the caller's role")
    void tokenCarriesTheCallersOwnRole() throws Exception {
        MockHttpSession session = signIn(customer);

        MvcResult dashboard = mockMvc.perform(get("/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn();

        String token = tokenFrom(dashboard);

        // An admin-only endpoint, called by a CUSTOMER holding the token the
        // dashboard just gave them.
        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    /**
     * Reads the token out of the rendered page rather than minting one here, so
     * the test observes what the browser is actually given. A page that rendered
     * an empty or malformed token would pass a service-level check and fail every
     * real click.
     */
    private String tokenFrom(MvcResult result) throws Exception {
        String html = result.getResponse().getContentAsString();
        // Either quote style: Thymeleaf's JavaScript inlining emits a
        // JSON-escaped, double-quoted string in place of the single-quoted
        // placeholder the template carries for static preview.
        Matcher matcher = Pattern.compile("const API_TOKEN = [\"']([^\"']*)[\"']").matcher(html);

        assertTrue(matcher.find(), "the dashboard must render an API token for its probes");
        String token = matcher.group(1);
        assertTrue(token.length() > 20, "the rendered token looks empty or truncated: " + token);
        return token;
    }

    private MockHttpSession signIn(User user) throws Exception {
        MvcResult result = mockMvc.perform(formLogin("/login")
                        .user("username", user.getEmail())
                        .password("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private User persistUser(UserRole role) {
        String tag = UUID.randomUUID().toString().substring(0, 8);

        User user = new User();
        user.setUsername("ui-" + tag);
        user.setEmail("ui-" + tag + "@example.test");
        user.setFullName("UI Fixture " + tag);
        user.setRole(role);
        user.setAuthProvider(AuthProvider.LOCAL);
        user.setEnabled(true);
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));

        return userRepository.save(user);
    }
}
