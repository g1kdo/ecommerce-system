package rw.smart.ecommerce.core.ui.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import rw.smart.ecommerce.security.AppUserPrincipal;
import rw.smart.ecommerce.security.mfa.MfaPolicy;
import rw.smart.ecommerce.security.mfa.MfaService;
import rw.smart.ecommerce.security.mfa.MfaSessionState;

/**
 * The two pages of the second-factor flow.
 *
 * Both live outside the paths {@code MfaAuthenticationFilter} protects, and they
 * have to: a challenge page behind the challenge is a redirect loop.
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class MfaController {

    private static final String DEFAULT_TARGET = "/dashboard";

    private final MfaService mfaService;
    private final MfaPolicy policy;

    /**
     * Enrolment: shows a QR code and holds the secret in the session until a
     * first code confirms it.
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/mfa-setup")
    public String setupPage(@AuthenticationPrincipal AppUserPrincipal principal,
                            HttpServletRequest request,
                            Model model) {

        // Re-offering the held secret rather than minting a new one on every
        // render. Without this, refreshing the page after scanning would leave
        // the authenticator holding a secret the server has already forgotten,
        // and every code it produced would be rejected.
        String secret = MfaSessionState.pendingSecret(request);
        if (secret == null) {
            secret = mfaService.generateSecret();
            MfaSessionState.holdPendingSecret(request, secret);
        }

        model.addAttribute("qrCode", mfaService.qrCodeDataUri(secret, principal.getEmail()));
        model.addAttribute("manualSecret", mfaService.formatForManualEntry(secret));
        model.addAttribute("mandatory", policy.isMandatoryFor(principal.getRole()));
        model.addAttribute("email", principal.getEmail());
        return "mfa-setup";
    }

    @PreAuthorize("isAuthenticated()")
    @PostMapping("/mfa-setup")
    public String confirmEnrolment(@AuthenticationPrincipal AppUserPrincipal principal,
                                   @RequestParam String code,
                                   HttpServletRequest request,
                                   Model model) {

        String pending = MfaSessionState.pendingSecret(request);

        if (!mfaService.confirmEnrolment(principal.getId(), pending, code)) {
            model.addAttribute("error", "That code did not match. Check your authenticator and try again.");
            return setupPage(principal, request, model);
        }

        // The enrolling session is treated as verified. The user has just proved
        // possession of the factor one request ago; challenging them again for
        // the same thing would be ceremony.
        MfaSessionState.clearPendingSecret(request);
        MfaSessionState.markVerified(request);

        return "redirect:" + MfaSessionState.consumeTarget(request, DEFAULT_TARGET);
    }

    /** The challenge for an account that has already enrolled. */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/mfa-verify")
    public String verifyPage(@AuthenticationPrincipal AppUserPrincipal principal, Model model) {
        model.addAttribute("email", principal.getEmail());
        return "mfa-verify";
    }

    @PreAuthorize("isAuthenticated()")
    @PostMapping("/mfa-verify")
    public String verify(@AuthenticationPrincipal AppUserPrincipal principal,
                         @RequestParam String code,
                         HttpServletRequest request,
                         Model model) {

        if (!mfaService.verifyEnrolledCode(principal.getId(), code)) {
            // The message says nothing about why. "Expired" and "wrong" are
            // different facts, and telling them apart tells anyone guessing
            // whether they are close.
            model.addAttribute("error", "That code is not valid. Try the current one from your app.");
            model.addAttribute("email", principal.getEmail());
            return "mfa-verify";
        }

        MfaSessionState.markVerified(request);
        return "redirect:" + MfaSessionState.consumeTarget(request, DEFAULT_TARGET);
    }
}
