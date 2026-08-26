package rw.smart.ecommerce.core.ui.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
                        Model model) {

        if (error != null) {
            // Deliberately vague, and for the same reason AppUserDetailsService
            // throws one message for both cases: distinguishing "no such account"
            // from "wrong password" turns this form into an account enumerator.
            model.addAttribute("error", "E-mail or password is incorrect.");
        }
        if (logout != null) {
            model.addAttribute("message", "You have been signed out.");
        }
        return "login";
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
                            Model model) {

        UserResponse profile = userService.findByLogin(principal.getEmail());

        model.addAttribute("profile", profile);
        model.addAttribute("principalId", principal.getId());
        model.addAttribute("role", principal.getRole());
        model.addAttribute("authProvider", principal.getAuthProvider());
        model.addAttribute("authorities", authentication.getAuthorities());
        model.addAttribute("mfaEnrolled", mfaService.isEnrolled(principal.getId()));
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
