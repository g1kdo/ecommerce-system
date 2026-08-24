package rw.smart.ecommerce.core.user;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.service.UserService;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the one security rule in this codebase that works by override.
 *
 * {@code UserController} carries {@code @PreAuthorize("hasRole('ADMIN')")} on the
 * class. The two self-service endpoints override it with
 * {@code isAuthenticated()}. Spring Security resolves the most specific
 * annotation and does <em>not</em> combine the two — which is what makes this
 * work, and also what would make it dangerous if it ever resolved the other way
 * round: every admin endpoint on the controller would silently open up to any
 * signed-in customer.
 *
 * That is not something to take on faith from a comment, so this drives real HTTP
 * with real credentials and checks both directions — the customer reaches
 * {@code /me} and is refused everything else on the controller.
 *
 * <h4>Why the JDK's own client</h4>
 *
 * {@code TestRestTemplate} does not exist in Spring Boot 4; RestTemplate is on
 * its way out and the replacement is {@code RestTestClient}. {@code HttpClient}
 * ships with the JDK, adds no dependency, and makes the Basic credentials on each
 * request impossible to miss — which is the thing under test.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DisplayName("User endpoint authorization")
class UserEndpointAuthorizationTest {

    private static final String PASSWORD = "a-known-test-password";

    @LocalServerPort
    private int port;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    private UserResponse customer;
    private UserResponse otherCustomer;

    @BeforeEach
    void setUp() {
        String tag = UUID.randomUUID().toString().substring(0, 8);

        customer = userService.create(new UserRequest(
                "authz" + tag, "authz-" + tag + "@example.test", PASSWORD,
                "Authz Fixture", null, UserRole.CUSTOMER));

        otherCustomer = userService.create(new UserRequest(
                "other" + tag, "other-" + tag + "@example.test", PASSWORD,
                "Someone Else", null, UserRole.CUSTOMER));
    }

    @AfterEach
    void tearDown() {
        userRepository.deleteById(customer.id());
        userRepository.deleteById(otherCustomer.id());
    }

    @Test
    @DisplayName("a customer can read their own account")
    void customerCanReadThemselves() throws Exception {
        HttpResponse<String> response = asCustomer("GET", "/api/v1/users/me", null);

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains(customer.email()),
                "the response should be this caller's own account: " + response.body());
    }

    @Test
    @DisplayName("a customer can patch their own account")
    void customerCanPatchThemselves() throws Exception {
        HttpResponse<String> response =
                asCustomer("PATCH", "/api/v1/users/me", "{\"fullName\":\"Renamed By Themselves\"}");

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("Renamed By Themselves"));
    }

    @Test
    @DisplayName("a customer cannot list every account")
    void customerCannotListEveryone() throws Exception {
        assertEquals(403, asCustomer("GET", "/api/v1/users", null).statusCode(),
                "the class-level ADMIN rule must still hold for everything the overrides do not name");
    }

    @Test
    @DisplayName("a customer cannot read another account by id")
    void customerCannotReadOthers() throws Exception {
        assertEquals(403, asCustomer("GET", "/api/v1/users/" + otherCustomer.id(), null).statusCode());
    }

    @Test
    @DisplayName("a customer cannot patch another account by id")
    void customerCannotPatchOthers() throws Exception {
        HttpResponse<String> response =
                asCustomer("PATCH", "/api/v1/users/" + otherCustomer.id(), "{\"fullName\":\"Hijacked\"}");

        assertEquals(403, response.statusCode());
        assertEquals("Someone Else", userRepository.findById(otherCustomer.id()).orElseThrow().getFullName(),
                "the refusal must also mean nothing was written");
    }

    @Test
    @DisplayName("a customer cannot look a customer up by order")
    void customerCannotUseTheOrderLookup() throws Exception {
        assertEquals(403, asCustomer("GET", "/api/v1/users/by-order/1", null).statusCode());
    }

    @Test
    @DisplayName("with no credentials at all, even /me is refused")
    void anonymousIsRefused() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/users/me")).GET().build();

        assertEquals(401, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    private HttpResponse<String> asCustomer(String method, String path, String body)
            throws IOException, InterruptedException {

        HttpRequest.BodyPublisher payload = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body);

        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("Authorization", basicAuth(customer.email()))
                .header("Content-Type", "application/json")
                .method(method, payload)
                .build();

        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String basicAuth(String login) {
        String raw = login + ":" + PASSWORD;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
