package rw.smart.ecommerce.core.user;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.dto.ProfileUpdateRequest;
import rw.smart.ecommerce.core.user.dto.UserPatchRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.utils.exceptions.DuplicateResourceException;
import rw.smart.ecommerce.utils.exceptions.InvalidInputException;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Partial updates and the self-service path.
 *
 * The interesting assertions are the ones about what a patch does <em>not</em>
 * touch, and the one about {@code role} — a customer editing their own profile
 * must not be able to grant themselves one, and here that is guaranteed by
 * {@link ProfileUpdateRequest} not having the field rather than by a check that
 * could be forgotten.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Partial user updates and self-service")
class UserSelfServiceTest {

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<Long> created = new ArrayList<>();
    private User customer;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        customer = save("patch" + tag, "patch-" + tag + "@example.test", "Original Name", "+250788000123");
    }

    @AfterEach
    void tearDown() {
        created.forEach(id -> userRepository.findById(id).ifPresent(userRepository::delete));
        created.clear();
    }

    @Test
    @DisplayName("patching one field leaves every other field alone")
    void patchTouchesOnlyWhatWasSent() {
        UserResponse patched = userService.patch(customer.getId(),
                new UserPatchRequest(null, null, null, "Renamed Person", null, null));

        assertEquals("Renamed Person", patched.fullName());

        // The whole point: five fields were not sent and must be untouched.
        assertEquals("patch" + tag, patched.username());
        assertEquals("patch-" + tag + "@example.test", patched.email());
        assertEquals("+250788000123", patched.phone());
        assertEquals(UserRole.CUSTOMER, patched.role());

        assertTrue(passwordEncoder.matches("original-password", reload().getPasswordHash()),
                "an omitted password must not have been re-hashed from null");
    }

    @Test
    @DisplayName("an empty string clears the phone, an omitted field does not")
    void emptyStringClearsThePhone() {
        userService.patch(customer.getId(), new UserPatchRequest(null, null, null, null, "", null));
        assertNull(reload().getPhone(), "an empty string is how a caller asks to clear the only nullable column");

        userService.patch(customer.getId(), new UserPatchRequest(null, null, null, "Another Name", null, null));
        assertNull(reload().getPhone(), "a later patch that omits phone must not resurrect it");
    }

    @Test
    @DisplayName("a patch that changes nothing is rejected rather than silently accepted")
    void emptyPatchIsRejected() {
        assertThrows(InvalidInputException.class, () -> userService.patch(customer.getId(),
                new UserPatchRequest(null, null, null, null, null, null)));
    }

    @Test
    @DisplayName("resending the value a user already has is not a conflict with itself")
    void unchangedUniqueValuesAreNotConflicts() {
        UserResponse patched = userService.patch(customer.getId(), new UserPatchRequest(
                "patch" + tag, "patch-" + tag + "@example.test", null, null, null, null));

        assertEquals("patch" + tag, patched.username());
    }

    @Test
    @DisplayName("taking another account's e-mail is still a conflict")
    void takenEmailIsRejected() {
        User other = save("other" + tag, "other-" + tag + "@example.test", "Other Person", null);

        assertThrows(DuplicateResourceException.class, () -> userService.patch(customer.getId(),
                new UserPatchRequest(null, other.getEmail(), null, null, null, null)));
    }

    @Test
    @DisplayName("a patch re-hashes the password rather than storing it")
    void passwordIsHashedOnPatch() {
        userService.patch(customer.getId(),
                new UserPatchRequest(null, null, "a-brand-new-password", null, null, null));

        String stored = reload().getPasswordHash();

        assertTrue(passwordEncoder.matches("a-brand-new-password", stored));
        assertTrue(stored.startsWith("{bcrypt}"), "stored as " + stored);
    }

    @Test
    @DisplayName("a user is resolved from their login, by e-mail or by username")
    void findsSelfByEitherLogin() {
        assertEquals(customer.getId(), userService.findByLogin(customer.getEmail()).id());
        assertEquals(customer.getId(), userService.findByLogin(customer.getUsername()).id(),
                "sign-in accepts either, so self-lookup has to as well");
    }

    @Test
    @DisplayName("self-service updates the caller's own account")
    void selfServiceUpdatesTheCaller() {
        UserResponse updated = userService.updateOwnProfile(customer.getEmail(),
                new ProfileUpdateRequest(null, null, null, "Self Edited", null));

        assertEquals("Self Edited", updated.fullName());
        assertEquals(customer.getId(), updated.id());
    }

    @Test
    @DisplayName("self-service cannot change a role, because the request has no role field")
    void selfServiceCannotEscalate() {
        userService.updateOwnProfile(customer.getEmail(),
                new ProfileUpdateRequest(null, null, null, "Still A Customer", null));

        assertEquals(UserRole.CUSTOMER, reload().getRole());

        // The guarantee is structural rather than a runtime check: widening the
        // self-service request to the admin one always produces a null role, so
        // applyPatch has nothing to set.
        assertNull(new ProfileUpdateRequest("a", null, null, null, null).asPatch().role());
    }

    @Test
    @DisplayName("an unknown principal is a 404, not a crash")
    void unknownLoginIsNotFound() {
        assertThrows(ResourceNotFoundException.class, () -> userService.findByLogin("ghost@example.test"));
    }

    @Test
    @DisplayName("an order with no such id reports the order missing, not the user")
    void byOrderReportsTheOrderWhenMissing() {
        ResourceNotFoundException thrown = assertThrows(ResourceNotFoundException.class,
                () -> userService.findByOrderId(Long.MAX_VALUE));

        assertTrue(thrown.getMessage().contains("Order"),
                "the caller asked about an order; saying 'User not found' sends them looking in the wrong place: "
                        + thrown.getMessage());
    }

    private User reload() {
        User reloaded = userRepository.findById(customer.getId()).orElseThrow();
        assertNotNull(reloaded);
        return reloaded;
    }

    private User save(String username, String email, String fullName, String phone) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode("original-password"));
        user.setFullName(fullName);
        user.setPhone(phone);
        user.setRole(UserRole.CUSTOMER);

        User saved = userRepository.save(user);
        created.add(saved.getId());
        return saved;
    }
}
