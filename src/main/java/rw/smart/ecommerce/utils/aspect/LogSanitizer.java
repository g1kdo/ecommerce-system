package rw.smart.ecommerce.utils.aspect;

import java.lang.reflect.RecordComponent;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Turns a method argument or return value into something safe to put in a log.
 *
 * This class is the reason {@link MethodLoggingAspect} is not four lines long.
 * An aspect that logs every service argument is a good idea exactly until it
 * logs {@code createUser(UserRequest[username=admin, password=hunter2, ...])} —
 * records have a generated {@code toString} that prints every component, so the
 * naive version writes plaintext passwords into a file that outlives the process
 * and gets copied into bug reports.
 *
 * Three rules, in order:
 *
 * <ol>
 *   <li>A parameter whose <em>name</em> looks like a credential is replaced
 *       outright.</li>
 *   <li>A record with a component whose name looks like a credential is replaced
 *       as a whole. Not the one component — the whole object, because redacting
 *       component-by-component means reimplementing {@code toString} and getting
 *       it wrong the day someone adds a field.</li>
 *   <li>Everything else is rendered, then truncated. A page of twenty products
 *       is not a useful log line, and a log line nobody reads is worse than no
 *       log line because it pushes the useful ones out of the file.</li>
 * </ol>
 *
 * The matching is deliberately crude and errs towards redacting. A log missing a
 * value is an inconvenience; a log containing a password is an incident.
 */
final class LogSanitizer {

    private static final String REDACTED = "***";

    /** Rendered values longer than this are cut short. */
    private static final int MAX_LENGTH = 120;

    /**
     * Substrings that make a name suspicious. Matched case-insensitively against
     * parameter names and record component names.
     *
     * {@code hash} is here so that {@code passwordHash} is caught even if
     * {@code password} were ever removed from this set, and because a stored hash
     * is not something to scatter through logs either.
     */
    private static final Set<String> SECRET_HINTS = Set.of(
            "password", "secret", "token", "credential", "apikey", "api_key", "hash");

    private LogSanitizer() {
        // utility class, no instances
    }

    /**
     * @param name  the parameter name, or null when it is not available
     * @param value the argument
     */
    static String argument(String name, Object value) {
        if (looksSecret(name)) return REDACTED;
        return render(value);
    }

    static String result(Object value) {
        return render(value);
    }

    private static String render(Object value) {
        if (value == null) return "null";

        // Size rather than contents: the interesting fact about a returned list
        // is how many rows came back, and the contents would blow the limit
        // below on every call anyway.
        if (value instanceof Collection<?> collection) return shortTypeOf(value) + "[" + collection.size() + "]";
        if (value instanceof Map<?, ?> map) return shortTypeOf(value) + "{" + map.size() + "}";

        if (holdsSecret(value.getClass())) return shortTypeOf(value) + "(" + REDACTED + ")";

        return truncate(String.valueOf(value));
    }

    /** True when the class is a record carrying a component that looks secret. */
    private static boolean holdsSecret(Class<?> type) {
        if (!type.isRecord()) return false;

        for (RecordComponent component : type.getRecordComponents()) {
            if (looksSecret(component.getName())) return true;
        }
        return false;
    }

    private static boolean looksSecret(String name) {
        if (name == null || name.isBlank()) return false;

        String lower = name.toLowerCase();
        return SECRET_HINTS.stream().anyMatch(lower::contains);
    }

    private static String truncate(String rendered) {
        if (rendered.length() <= MAX_LENGTH) return rendered;
        return rendered.substring(0, MAX_LENGTH) + "... (" + rendered.length() + " chars)";
    }

    private static String shortTypeOf(Object value) {
        return value.getClass().getSimpleName();
    }
}
