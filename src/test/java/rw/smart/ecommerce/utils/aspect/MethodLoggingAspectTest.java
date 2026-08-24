package rw.smart.ecommerce.utils.aspect;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import rw.smart.ecommerce.core.category.dto.CategoryRequest;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryService;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The aspect, exercised through real service calls with the log captured.
 *
 * {@link LogSanitizerTest} proves the redaction rules in isolation; this proves
 * they are actually reached — that the aspect is advising the service layer, that
 * it is passing parameter names through, and that a password handed to
 * {@code createUser} does not appear anywhere in the output.
 *
 * The appender is attached to the root logger rather than to one category,
 * because the interesting failure is a password turning up in a line nobody
 * expected to be looking at.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Service-layer logging aspect")
class MethodLoggingAspectTest {

    private static final String PASSWORD = "correct-horse-battery-staple";

    @Autowired
    private UserService userService;

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private UserRepository userRepository;

    private ch.qos.logback.classic.Logger rootLogger;
    private ch.qos.logback.classic.Logger appLogger;
    private ListAppender<ILoggingEvent> captured;
    private Level originalRootLevel;
    private Level originalAppLevel;

    @BeforeEach
    void captureLogs() {
        rootLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        originalRootLevel = rootLogger.getLevel();
        rootLogger.setLevel(Level.DEBUG);

        // Setting the root logger is not enough. application-test.properties
        // pins rw.smart.ecommerce to INFO, and an explicit level on a parent
        // category beats the root - so the aspect would correctly decline to
        // build any DEBUG line and this test would fail for the wrong reason.
        appLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("rw.smart.ecommerce");
        originalAppLevel = appLogger.getLevel();
        appLogger.setLevel(Level.DEBUG);

        captured = new ListAppender<>();
        captured.start();
        rootLogger.addAppender(captured);
    }

    @AfterEach
    void releaseLogs() {
        rootLogger.detachAppender(captured);
        captured.stop();
        rootLogger.setLevel(originalRootLevel);
        appLogger.setLevel(originalAppLevel);
    }

    @Test
    @DisplayName("logs entry and exit for a service call, with the argument named")
    void logsEntryAndExit() {
        CategoryResponse created = categoryService.create(
                new CategoryRequest("Aspect fixture " + UUID.randomUUID().toString().substring(0, 8), "test"));

        try {
            assertTrue(lines().stream().anyMatch(line -> line.startsWith("-> CategoryServiceImpl.create(")),
                    "no entry line; the aspect is not advising the service layer");
            assertTrue(lines().stream().anyMatch(line -> line.contains("request=CategoryRequest")),
                    "the parameter name is missing, so -parameters is not reaching the signature");
            assertTrue(lines().stream().anyMatch(line -> line.startsWith("<- CategoryServiceImpl.create returned")),
                    "no exit line");
        } finally {
            categoryService.delete(created.id());
        }
    }

    @Test
    @DisplayName("a password handed to the service never appears in any log line")
    void passwordIsNeverLogged() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        UserResponse created = userService.create(new UserRequest(
                "aspect" + tag, "aspect-" + tag + "@example.test", PASSWORD,
                "Aspect Fixture", null, UserRole.CUSTOMER));

        try {
            List<String> emitted = lines();

            assertTrue(emitted.stream().anyMatch(line -> line.contains("UserServiceImpl.create")),
                    "the call was not logged at all, so this test would pass vacuously");

            assertFalse(emitted.stream().anyMatch(line -> line.contains(PASSWORD)),
                    "the password reached the log");

            assertTrue(emitted.stream().anyMatch(line -> line.contains("UserRequest(***)")),
                    "the request should be logged as redacted rather than omitted entirely");
        } finally {
            userRepository.deleteById(created.id());
        }
    }

    @Test
    @DisplayName("a failure is logged at WARN with the arguments that caused it")
    void logsFailuresWithArguments() {
        assertThrows(ResourceNotFoundException.class, () -> userService.findById(Long.MAX_VALUE));

        assertTrue(captured.list.stream()
                        .filter(event -> event.getLevel() == Level.WARN)
                        .anyMatch(event -> event.getFormattedMessage().contains("UserServiceImpl.findById")
                                && event.getFormattedMessage().contains("ResourceNotFoundException")),
                "a failed call should say which method failed and with what: " + lines());
    }

    private List<String> lines() {
        return captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
