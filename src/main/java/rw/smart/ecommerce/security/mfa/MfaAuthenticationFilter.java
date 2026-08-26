package rw.smart.ecommerce.security.mfa;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import rw.smart.ecommerce.security.AppUserPrincipal;

import java.io.IOException;

/**
 * Holds an authenticated session at the door until it has presented a second
 * factor.
 *
 * <h2>Why a filter and not a {@code @PreAuthorize} expression</h2>
 *
 * Method security can refuse a request, but it cannot usefully redirect one. The
 * answer to "you are signed in but have not finished authenticating" is not a
 * 403 page — it is the challenge itself. Only something in the filter chain can
 * send a browser there and bring it back afterwards.
 *
 * It also means the rule is stated once, over paths, rather than repeated on
 * every handler that happens to be sensitive. A protected route added later is
 * covered by the pattern; a missing annotation would not have been noticed.
 *
 * <h2>The order of the checks matters</h2>
 *
 * Each one exists to avoid a distinct failure:
 *
 * <ol>
 *   <li><b>Not a protected path</b> — let it through, or the login page and the
 *       challenge itself become unreachable and the redirect loops forever.</li>
 *   <li><b>Not authenticated</b> — let it through, so the ordinary entry point
 *       sends the caller to sign in first. Redirecting to a second factor before
 *       the first would be nonsense.</li>
 *   <li><b>Already verified</b> — let it through. This is the common case and it
 *       costs one session-attribute read.</li>
 *   <li><b>Not enrolled and not obliged to be</b> — let it through. A customer
 *       who has never set up an authenticator must not be locked out of their own
 *       order history to protect it.</li>
 *   <li><b>Not enrolled but obliged to be</b> — redirect to setup.</li>
 *   <li><b>Enrolled</b> — redirect to the challenge.</li>
 * </ol>
 *
 * The enrolment lookup is last on purpose: it is the only branch that touches the
 * database, and by the time it runs every cheaper reason to skip it has been
 * ruled out.
 */
@Slf4j
@RequiredArgsConstructor
public class MfaAuthenticationFilter extends OncePerRequestFilter {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final MfaPolicy policy;
    private final MfaService mfaService;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {

        if (!isProtected(request) || MfaSessionState.isVerified(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        AppUserPrincipal principal = currentPrincipal();
        if (principal == null) {
            // Unauthenticated, or authenticated by something that is not this
            // application's own principal. Either way the entry point downstream
            // is better placed to decide than this filter is.
            filterChain.doFilter(request, response);
            return;
        }

        boolean enrolled = mfaService.isEnrolled(principal.getId());
        boolean mandatory = policy.isMandatoryFor(principal.getRole());

        if (!enrolled && !mandatory) {
            filterChain.doFilter(request, response);
            return;
        }

        String destination = enrolled ? policy.getVerificationUrl() : policy.getSetupUrl();
        MfaSessionState.rememberTarget(request, requestedUrl(request));

        log.debug("Holding {} at the second factor; sending to {}", principal.getEmail(), destination);
        response.sendRedirect(request.getContextPath() + destination);
    }

    private boolean isProtected(HttpServletRequest request) {
        String path = pathWithinApplication(request);
        return policy.getProtectedPaths().stream().anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }

    private AppUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) return null;

        return authentication.getPrincipal() instanceof AppUserPrincipal principal ? principal : null;
    }

    /** The path the patterns are matched against, with any context path removed. */
    private String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        return context != null && !context.isEmpty() && uri.startsWith(context)
                ? uri.substring(context.length())
                : uri;
    }

    /** Where the caller was heading, query string included, so the return is exact. */
    private String requestedUrl(HttpServletRequest request) {
        String path = pathWithinApplication(request);
        String queryString = request.getQueryString();
        return queryString == null ? path : path + "?" + queryString;
    }
}
