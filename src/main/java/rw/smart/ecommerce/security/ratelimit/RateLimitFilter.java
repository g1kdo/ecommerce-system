package rw.smart.ecommerce.security.ratelimit;

import tools.jackson.databind.json.JsonMapper;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * Token-bucket throttling, applied before anything expensive happens.
 *
 * <h2>Why this runs ahead of the security filter chain</h2>
 *
 * A limiter that has to authenticate the caller before deciding whether to serve
 * them has already spent the resource it exists to protect: a login flood would
 * cost one BCrypt verification <em>per attempt</em>, which is exactly the denial
 * of service the limit is meant to prevent. So this registers at
 * {@code SecurityProperties.DEFAULT_FILTER_ORDER - 10} — see
 * {@code RateLimitConfig} — ahead of the whole {@code springSecurityFilterChain}.
 *
 * <h2>The consequence: the key is the source address, never the principal</h2>
 *
 * Running before authentication means there is no {@code SecurityContext} to
 * read. The tempting workaround — decode the bearer token's {@code sub} claim
 * without verifying the signature — is a hole rather than a shortcut: the claim
 * is attacker-controlled, so rotating it mints unlimited buckets. Unverified
 * input cannot be a rate-limit key.
 *
 * Tiers are therefore chosen by <b>request path</b>, and the key is the source
 * address. {@code X-Forwarded-For} is honoured only when
 * {@code app.ratelimit.trust-forwarded-for} is on, because it is a header the
 * client sets and trusting it unconditionally makes the limiter bypassable with
 * one line of curl.
 *
 * <h2>The limitation, stated plainly</h2>
 *
 * Everyone behind one corporate NAT or a mobile carrier's CGNAT shares a bucket.
 * That is the unavoidable price of enforcing before authentication, and the tier
 * capacities are set with the shared case in mind — which is why public reads
 * get a hundred a minute rather than the twenty a single person needs.
 *
 * <h2>Why a servlet filter rather than an AOP aspect</h2>
 *
 * An aspect around the controller methods would run <em>after</em> request
 * parsing, session lookup, authentication, CSRF and authorisation — every cost
 * the limit exists to avoid paying for traffic that will be refused. It would
 * also be silent on requests that never reach a controller, which is most of
 * what a flood consists of.
 */
@Slf4j
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    /**
     * Never limited.
     *
     * The probe paths are the load-bearing entries. Rate-limiting a Kubernetes
     * liveness probe gets the pod restarted under exactly the load the limiter
     * was protecting it from — the limiter would then be the outage. The rest are
     * static documentation surfaces and the error dispatch, which must stay
     * reachable so a refusal can be rendered at all.
     */
    private static final List<String> EXEMPT_PATTERNS = List.of(
            "/actuator/health/**",
            "/actuator/info",
            "/error",
            "/favicon.ico",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/graphiql/**",
            "/css/**",
            "/js/**");

    /** Obtaining or renewing a credential — the brute-force surface. */
    private static final List<String> AUTHENTICATION_PATTERNS = List.of(
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/api/v1/session/login",
            "/login",
            "/mfa/**");

    /** Aggregates over the whole order history: the most expensive reads here. */
    private static final List<String> REPORTING_PATTERNS = List.of(
            "/api/v1/reports/**",
            "/api/v1/analytics/**");

    /** Browsing the catalogue, which must not require an account. */
    private static final List<String> PUBLIC_READ_PATTERNS = List.of(
            "/api/v1/products/**",
            "/api/v1/categories/**",
            "/api/v1/reviews/**");

    private static final List<String> SAFE_METHODS = List.of("GET", "HEAD", "OPTIONS", "QUERY");

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final RateLimitRegistry registry;
    private final RateLimitProperties properties;

    /**
     * Jackson 3's {@code tools.jackson.databind.json.JsonMapper}, not Jackson 2's
     * {@code com.fasterxml.jackson.databind.ObjectMapper}. Spring Boot 4 ships
     * Jackson 3 and registers only the former; asking for the latter is a
     * context that fails to start with "no qualifying bean", which is a confusing
     * error to meet from a class that has nothing to do with serialisation
     * configuration.
     */
    private final JsonMapper jsonMapper;

    /**
     * {@code shouldNotFilter} rather than an early return in
     * {@code doFilterInternal}: the exemption is a property of the request, not a
     * branch in the enforcement logic, and expressing it here keeps the two from
     * drifting apart.
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.isEnabled()) return true;

        String path = request.getRequestURI();
        return EXEMPT_PATTERNS.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {

        RateLimitTier tier = classify(request);
        String clientKey = resolveClientKey(request);

        ConsumptionProbe probe = registry.tryConsume(tier, clientKey);
        RateLimitProperties.TierLimit limit = properties.limitFor(tier);

        // Written on every response, allowed or refused. A client that can see
        // its remaining allowance can pace itself; one that only finds out by
        // being refused has no way to be well behaved.
        response.setHeader("X-RateLimit-Limit", Long.toString(limit.getCapacity()));
        response.setHeader("X-RateLimit-Remaining", Long.toString(Math.max(0, probe.getRemainingTokens())));

        if (probe.isConsumed()) {
            chain.doFilter(request, response);
            return;
        }

        reject(request, response, tier, probe);
    }

    /**
     * First match wins, and the order is deliberate: authentication is checked
     * before everything so that a login attempt cannot be reclassified into a
     * more generous tier by a path that also matches something else.
     *
     * The fallthrough is {@code MUTATION} rather than {@code PUBLIC_READ}. A path
     * this method does not recognise is one added since it was last read, and the
     * safe assumption about an unrecognised endpoint is that it does something.
     */
    private RateLimitTier classify(HttpServletRequest request) {
        String path = request.getRequestURI();

        if (matchesAny(AUTHENTICATION_PATTERNS, path)) return RateLimitTier.AUTHENTICATION;
        if (matchesAny(REPORTING_PATTERNS, path)) return RateLimitTier.REPORTING;

        // Only the read methods on the catalogue are the cheap tier. A POST to
        // /api/v1/products is an administrator creating one, and it belongs with
        // the writes. QUERY is in the safe list because the catalogue search
        // uses it - see HttpQueryRequestCondition.
        if (matchesAny(PUBLIC_READ_PATTERNS, path) && SAFE_METHODS.contains(request.getMethod())) {
            return RateLimitTier.PUBLIC_READ;
        }

        return RateLimitTier.MUTATION;
    }

    private boolean matchesAny(List<String> patterns, String path) {
        return patterns.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    /**
     * The source address, and only a trusted one.
     *
     * When {@code trustForwardedFor} is on, the <em>first</em> entry of
     * {@code X-Forwarded-For} is taken: proxies append, so the list reads
     * client, then each hop, and the last entry is the nearest proxy rather than
     * the caller. A client can still prepend a forged entry, which is precisely
     * why this is off unless a proxy that overwrites the header is the only
     * thing that can reach the port.
     */
    private String resolveClientKey(HttpServletRequest request) {
        if (properties.isTrustForwardedFor()) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                int comma = forwarded.indexOf(',');
                return (comma < 0 ? forwarded : forwarded.substring(0, comma)).trim();
            }
        }

        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    /**
     * 429, with the two headers a well-behaved client needs to back off.
     *
     * {@code Retry-After} in seconds, rounded <b>up</b>: rounding down tells the
     * caller to retry a fraction of a second before a token exists, and a client
     * that obeys it is refused again and concludes the header is a lie. Floored
     * at one, because {@code Retry-After: 0} is an invitation to spin.
     *
     * The body is the same {@link StandardResponse} envelope every other endpoint
     * returns. This filter runs before Spring MVC, so nothing downstream will
     * wrap it — the envelope is written by hand rather than inherited, and that
     * is the reason this method exists at all.
     */
    private void reject(HttpServletRequest request, HttpServletResponse response,
                        RateLimitTier tier, ConsumptionProbe probe) throws IOException {

        long retryAfterSeconds = Math.max(1,
                Duration.ofNanos(probe.getNanosToWaitForRefill()).toSeconds()
                        + (probe.getNanosToWaitForRefill() % 1_000_000_000L > 0 ? 1 : 0));

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");

        StandardResponse<Object> body = StandardResponse.error(
                HttpStatus.TOO_MANY_REQUESTS,
                "Rate limit exceeded for this endpoint. Retry in " + retryAfterSeconds + " second(s).");

        jsonMapper.writeValue(response.getOutputStream(), body);

        // INFO, not WARN. Under an actual flood this line is the flood, and a
        // limiter that fills the disk it is protecting has swapped one outage
        // for another. The counters in RateLimitRegistry are the aggregate view.
        log.info("Rate limit hit: tier={} path={} method={}", tier, request.getRequestURI(), request.getMethod());
    }
}
