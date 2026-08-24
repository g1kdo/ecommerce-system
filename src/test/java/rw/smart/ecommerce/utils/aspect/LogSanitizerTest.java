package rw.smart.ecommerce.utils.aspect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.enums.UserRole;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules that keep {@link MethodLoggingAspect} from writing secrets to disk.
 *
 * A plain unit test with no Spring context: these are pure functions, and the
 * one thing worth knowing about them is what they do with a password.
 */
@DisplayName("Log sanitisation")
class LogSanitizerTest {

    @ParameterizedTest(name = "parameter named {0}")
    @ValueSource(strings = {"password", "Password", "rawPassword", "newSecret", "apiKey", "authToken", "passwordHash"})
    @DisplayName("an argument whose name looks like a credential never reaches the log")
    void secretlyNamedArgumentsAreRedacted(String name) {
        assertEquals("***", LogSanitizer.argument(name, "hunter2"));
    }

    @ParameterizedTest(name = "parameter named {0}")
    @ValueSource(strings = {"id", "userId", "keyword", "quantity", "categoryName"})
    @DisplayName("an ordinary argument is rendered as itself")
    void ordinaryArgumentsSurvive(String name) {
        assertEquals("42", LogSanitizer.argument(name, 42));
    }

    @Test
    @DisplayName("a record carrying a password is redacted whole, not field by field")
    void recordsHoldingSecretsAreRedactedEntirely() {
        UserRequest request = new UserRequest(
                "kmugisha", "k@example.test", "hunter2", "Kevine Mugisha", null, UserRole.CUSTOMER);

        String rendered = LogSanitizer.argument("input", request);

        // The generated toString of a record prints every component, so the
        // naive version of this aspect would have logged the password verbatim.
        assertFalse(rendered.contains("hunter2"), "the password leaked: " + rendered);
        assertEquals("UserRequest(***)", rendered);
    }

    @Test
    @DisplayName("a record with nothing sensitive is rendered normally")
    void ordinaryRecordsAreRendered() {
        record Point(int x, int y) {
        }

        assertTrue(LogSanitizer.result(new Point(3, 4)).contains("x=3"));
    }

    @Test
    @DisplayName("collections are logged by size, not by contents")
    void collectionsAreSummarised() {
        assertEquals("ArrayList[3]", LogSanitizer.result(new java.util.ArrayList<>(List.of("a", "b", "c"))));
        assertEquals("HashMap{2}", LogSanitizer.result(new java.util.HashMap<>(Map.of("a", 1, "b", 2))));
    }

    @Test
    @DisplayName("a long value is truncated so one call cannot flood the file")
    void longValuesAreTruncated() {
        String rendered = LogSanitizer.result("x".repeat(500));

        assertTrue(rendered.length() < 200, "still " + rendered.length() + " characters");
        assertTrue(rendered.endsWith("(500 chars)"), "the original length should still be reported: " + rendered);
    }

    @Test
    @DisplayName("null is said rather than thrown on")
    void nullsAreSafe() {
        assertEquals("null", LogSanitizer.argument("anything", null));
        assertEquals("null", LogSanitizer.result(null));
        // A null parameter name happens when a class was compiled without
        // -parameters; it must not be mistaken for a secret or blow up.
        assertEquals("7", LogSanitizer.argument(null, 7));
    }
}
