package rw.smart.ecommerce.config.http;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.mvc.condition.RequestCondition;

/**
 * Matches a request whose method is {@code QUERY}.
 *
 * This is what {@code RequestMethodsRequestCondition} would do if
 * {@code RequestMethod} had a {@code QUERY} constant. It does not, so the same
 * job is done through the custom-condition slot on {@code RequestMappingInfo}.
 *
 * The comparison is case-sensitive, matching how Spring treats every other
 * method token: RFC 9110 defines method names as case-sensitive, and quietly
 * accepting {@code query} would hide a client bug that a stricter server will
 * not forgive.
 */
public class HttpQueryRequestCondition implements RequestCondition<HttpQueryRequestCondition> {

    /**
     * The method token itself.
     *
     * Also used by {@code SecurityConfig} and the CORS configuration, which have
     * to name the same verb; a constant means they cannot disagree with this
     * over a typo.
     */
    public static final String METHOD = "QUERY";

    /**
     * Type-level and method-level conditions combine into one.
     *
     * Both operands are this same condition — the annotation is method-only, so
     * there is nothing to merge and no state to carry.
     */
    @Override
    public HttpQueryRequestCondition combine(HttpQueryRequestCondition other) {
        return this;
    }

    /** Non-null only for a {@code QUERY} request; null makes the whole mapping miss. */
    @Override
    public @Nullable HttpQueryRequestCondition getMatchingCondition(HttpServletRequest request) {
        return METHOD.equals(request.getMethod()) ? this : null;
    }

    /**
     * Two mappings that both carry this condition are equally specific.
     *
     * The ordering that matters is handled a level up: {@code RequestMappingInfo}
     * compares custom conditions through {@code RequestConditionHolder}, which
     * ranks a mapping that has one above a mapping that has none. That is what
     * lets a plain {@code @RequestMapping} fallback share this path to answer 405
     * for other verbs without becoming ambiguous with the {@code QUERY} handler.
     */
    @Override
    public int compareTo(HttpQueryRequestCondition other, HttpServletRequest request) {
        return 0;
    }

    /** Shown in the actuator mappings report and in mapping-conflict messages. */
    @Override
    public String toString() {
        return "[" + METHOD + "]";
    }
}
