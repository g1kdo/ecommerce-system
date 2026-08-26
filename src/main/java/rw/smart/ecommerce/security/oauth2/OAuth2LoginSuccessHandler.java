package rw.smart.ecommerce.security.oauth2;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.core.auth.service.AuthService;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.io.IOException;

/**
 * What happens once Google has confirmed who the caller is.
 *
 * <h2>Two callers, two right answers</h2>
 *
 * The handshake ends the same way regardless of who started it, but what should
 * happen next does not.
 *
 * A <b>browser</b> got here by clicking a link and following redirects. Handing
 * it a JSON body is a dead end — the person is left looking at a token they
 * cannot use and a page they did not ask for. What it needs is a session and a
 * redirect into the application.
 *
 * A <b>programmatic client</b> that drove the handshake itself wants the token
 * pair, and has no use for a session.
 *
 * The two are told apart by the {@code Accept} header, which a top-level browser
 * navigation always sends as {@code text/html}.
 *
 * <h2>The principal is swapped on the browser path</h2>
 *
 * {@link OAuth2UserPrincipal} wraps the application's own principal so the
 * OAuth2 filter gets the {@code OAuth2User} it insists on. Everything downstream
 * — the MFA filter, the ABAC rules, {@code @AuthenticationPrincipal} on the
 * controllers — expects an {@link AppUserPrincipal}. Storing the wrapper in the
 * session would leave a Google session that the MFA filter silently waves
 * through and a dashboard whose principal argument is null.
 *
 * So the wrapper is unwrapped before the context is saved, which is what makes a
 * Google session genuinely indistinguishable from a password one.
 *
 * <h2>Why the tokens are never put in a redirect URL</h2>
 *
 * The convenient thing to do is redirect to the front end with the token in the
 * query string. It is also how tokens end up in browser history, in the
 * {@code Referer} sent to the next site visited, in reverse-proxy access logs and
 * in anything that samples URLs for analytics — none of them places a credential
 * can be recalled from. A redirect target is therefore not offered at all, rather
 * than offered with a warning attached.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

    /** Where a browser lands. The MFA filter intercepts from here if it must. */
    private static final String BROWSER_LANDING_URL = "/dashboard";

    private final AuthService authService;
    private final ObjectMapper objectMapper;

    private final SecurityContextRepository securityContextRepository =
            new HttpSessionSecurityContextRepository();

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {

        // LocalPrincipalHolder rather than one concrete wrapper. OIDC and plain
        // OAuth2 produce different principal types, and matching only one of them
        // is exactly what made Google sign-in fail — after the authentication had
        // already been written to the session, leaving a half-signed-in browser.
        if (!(authentication.getPrincipal() instanceof LocalPrincipalHolder principal)) {
            // Reachable only if a user service is replaced by one that does not
            // resolve a local account. Failing loudly beats issuing a token for
            // something this code has not actually identified.
            log.error("Provider login produced an unexpected principal type: {}. Both userService "
                            + "and oidcUserService must return a LocalPrincipalHolder.",
                    authentication.getPrincipal().getClass().getName());

            // The session now holds an authentication this application cannot
            // use. Clearing it prevents the half-signed-in state that produced a
            // null @AuthenticationPrincipal on every page afterwards.
            clearSession(request);
            response.sendRedirect(request.getContextPath() + "/login?oauth2_error=principal_type");
            return;
        }

        if (wantsHtml(request)) {
            completeBrowserLogin(request, response, principal);
            return;
        }

        completeApiLogin(request, response, principal);
    }

    /**
     * Keeps the session, replaces the principal with the application's own, and
     * redirects into the UI.
     *
     * No token is minted here. The dashboard mints one for itself once the
     * session has cleared any second factor, so a Google sign-in cannot hand out
     * an API credential before MFA has been satisfied.
     */
    private void completeBrowserLogin(HttpServletRequest request,
                                      HttpServletResponse response,
                                      LocalPrincipalHolder principal) throws IOException {

        AppUserPrincipal appUser = principal.delegate();

        UsernamePasswordAuthenticationToken authenticated =
                UsernamePasswordAuthenticationToken.authenticated(
                        appUser, null, appUser.getAuthorities());

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        SecurityContextHolder.setContext(context);
        // Saved explicitly. The chain has already run its context-persistence
        // filter by the time a success handler executes, so setting the holder
        // alone would be forgotten the moment this request ends.
        securityContextRepository.saveContext(context, request, response);

        log.info("Google sign-in completed for {}; redirecting to the dashboard", appUser.getEmail());
        response.sendRedirect(request.getContextPath() + BROWSER_LANDING_URL);
    }

    /** The original behaviour: a token pair, and no session left behind. */
    private void completeApiLogin(HttpServletRequest request,
                                  HttpServletResponse response,
                                  LocalPrincipalHolder principal) throws IOException {

        TokenResponse tokens = authService.issueForFederatedLogin(principal.delegate(), request);

        invalidateHandshakeSession(request);

        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        // The same envelope every other endpoint returns, so a client does not
        // need a special case for the one response that arrives after a redirect.
        objectMapper.writeValue(response.getWriter(),
                StandardResponse.ok("Signed in with Google successfully", tokens));
    }

    /**
     * A top-level browser navigation asks for HTML; an API client asks for JSON,
     * or for anything.
     *
     * Checked as a substring rather than by parsing the header, because the
     * question is only "did a browser navigate here". A client that genuinely
     * wants HTML and a token is not a case worth designing for.
     */
    private boolean wantsHtml(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        return accept != null && accept.contains(MediaType.TEXT_HTML_VALUE);
    }

    private void invalidateHandshakeSession(HttpServletRequest request) {
        clearSession(request);
    }

    /** Drops whatever the handshake left behind, if anything. */
    private void clearSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }
}
