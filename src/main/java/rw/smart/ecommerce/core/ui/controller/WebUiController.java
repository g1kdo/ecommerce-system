package rw.smart.ecommerce.core.ui.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.core.auth.service.AuthService;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.security.mfa.MfaService;

/**
 * The server-rendered pages.
 *
 * These exist to make the security model visible. Every claim the README makes —
 * that a customer cannot read a stranger's order, that staff may restock but not
 * delete, that a token expires in fifteen minutes — is exercisable here against
 * the real endpoints, which is a stronger form of documentation than a paragraph
 * saying so.
 *
 * Nothing here re-implements the API. The dashboard's probe buttons call the same
 * JSON endpoints any other client would, and show what comes back, status code
 * included.
 */
@Controller
@RequiredArgsConstructor
public class WebUiController {

    private final UserService userService;
    private final MfaService mfaService;
    private final AuthService authService;

    /**
     * An {@code ObjectProvider} rather than the bean itself: the OAuth2 client
     * auto-configuration registers a {@code ClientRegistrationRepository} only
     * when Google credentials are present, and the login page has to render
     * either way.
     */
    private final ObjectProvider<ClientRegistrationRepository> clientRegistrations;

    /**
     * The sign-in page.
     *
     * {@code error} and {@code logout} arrive as query flags from Spring
     * Security's own redirects, which is why they are read here rather than
     * carried in the session.
     */
    @GetMapping("/login")
    public String login(@RequestParam(required = false) String error,
                        @RequestParam(required = false) String logout,
                        // The name is spelled out because the redirect that sets it
                        // uses snake_case, matching the OAuth2 error codes it
                        // carries. Relying on the parameter's Java name would bind
                        // nothing and silently render no message at all.
                        @RequestParam(name = "oauth2_error", required = false) String oauth2Error,
                        Model model) {

        // Whether Google is actually configured, so the page can say so instead
        // of offering a button that leads nowhere. The registration repository
        // only exists when client credentials are set, which makes its presence
        // the same question.
        model.addAttribute("googleEnabled", clientRegistrations.getIfAvailable() != null);

        if ("session".equals(error)) {
            // Not a credential failure. Something left the session holding an
            // identity this application could not use, and it has been cleared.
            model.addAttribute("error", "Your session could not be read and has been reset. Please sign in again.");
        } else if (error != null) {
            // Deliberately vague, and for the same reason AppUserDetailsService
            // throws one message for both cases: distinguishing "no such account"
            // from "wrong password" turns this form into an account enumerator.
            model.addAttribute("error", "E-mail or password is incorrect.");
        }
        if (logout != null) {
            model.addAttribute("message", "You have been signed out.");
        }
        if (oauth2Error != null) {
            model.addAttribute("oauth2Error", describeOAuth2Failure(oauth2Error));
        }
        return "login";
    }

    /**
     * Turns a provider error code into something a person can act on.
     *
     * The codes are accurate and unhelpful — {@code authorization_request_not_found}
     * describes a mechanism, not a mistake, and the reader's actual question is
     * "what do I do now". Each branch answers that; anything unrecognised falls
     * through to a generic message rather than echoing the raw code as advice.
     */
    private String describeOAuth2Failure(String code) {
        return switch (code) {
            case "authorization_request_not_found" -> """
                    That sign-in attempt could not be matched to one this server started. \
                    It usually means the session was lost in between - the application \
                    restarted, the browser blocked the cookie, or the callback link was \
                    opened again after the fact. Starting again normally works.""";
            case "email_not_verified" -> """
                    Google has not verified that e-mail address, so it cannot be used to \
                    match an account here. Verify it with Google and try again.""";
            case "account_disabled" -> "That account has been disabled. Contact an administrator.";
            case "invalid_token_response", "invalid_id_token" -> """
                    The response from Google could not be validated. If this persists, check \
                    that the client id and secret belong to the same Google project.""";
            case "principal_type" -> """
                    Sign-in completed but the account could not be resolved locally. This is \
                    a server-side configuration problem and has been logged.""";
            case "access_denied" -> "You declined the permission request, so no account was shared.";
            default -> "Google sign-in did not complete. Please try again.";
        };
    }

    /**
     * Profile, roles and the protected actions available to this caller.
     *
     * Behind the MFA filter — see {@code EnableMultiFactorAuthentication}, whose
     * default protected paths include this one.
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/dashboard")
    public String dashboard(@AuthenticationPrincipal AppUserPrincipal principal,
                            Authentication authentication,
                            HttpServletRequest request,
                            Model model) {

        UserResponse profile = userService.findByLogin(principal.getEmail());

        // The page needs a bearer token, because its own session cookie will not
        // authenticate the API: that chain is stateless, so Spring Security never
        // reads the session there. See AuthService.issueForVerifiedSession for
        // why handing over a token beats teaching the API to read cookies.
        //
        // Minted here rather than at login on purpose. This handler sits behind
        // the MFA filter, so a session that has not cleared its second factor
        // never reaches this line and never receives a token.
        TokenResponse apiToken = authService.issueForVerifiedSession(principal, request);

        model.addAttribute("profile", profile);
        model.addAttribute("principalId", principal.getId());
        model.addAttribute("role", principal.getRole());
        model.addAttribute("authProvider", principal.getAuthProvider());
        model.addAttribute("authorities", authentication.getAuthorities());
        model.addAttribute("mfaEnrolled", mfaService.isEnrolled(principal.getId()));
        model.addAttribute("apiToken", apiToken.accessToken());
        model.addAttribute("apiTokenExpiresIn", apiToken.expiresInSeconds());
        return "dashboard";
    }

    /** The interactive console for the HTTP {@code QUERY} catalogue search. */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/catalog")
    public String catalog(@AuthenticationPrincipal AppUserPrincipal principal, Model model) {
        model.addAttribute("role", principal.getRole());
        return "catalog-search";
    }
}
