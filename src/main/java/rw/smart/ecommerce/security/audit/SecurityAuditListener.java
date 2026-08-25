package rw.smart.ecommerce.security.audit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.stereotype.Component;

/**
 * Turns the events Spring Security already publishes into audit records.
 *
 * Listening is the right shape here rather than instrumenting each call site.
 * Authentication can succeed or fail through HTTP Basic, through the JWT login
 * endpoint, through the form-login demo chain or through Google, and
 * authorization can be refused by a filter rule or by any one of the
 * {@code @PreAuthorize} annotations scattered across a dozen controllers.
 * Recording at each of those places would mean finding all of them, and then
 * finding them again every time one is added.
 *
 * The two authentication events come for free — {@code ProviderManager}
 * publishes them. The authorization one does not: it requires a
 * {@code SpringAuthorizationEventPublisher} bean, which
 * {@link SecurityAuditConfig} registers. Without that bean this listener would
 * compile, read correctly, and never fire for a denial.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityAuditListener {

    private final SecurityEventPublisher securityEvents;

    @EventListener
    public void onAuthenticationSuccess(AuthenticationSuccessEvent event) {
        String principal = event.getAuthentication().getName();
        String role = event.getAuthentication().getAuthorities().stream()
                .findFirst()
                .map(Object::toString)
                .orElse(null);

        securityEvents.recordFromContext(SecurityEventType.LOGIN_SUCCESS, principal, role,
                "Authenticated via " + event.getAuthentication().getClass().getSimpleName());
    }

    /**
     * Catches every failure subtype — bad credentials, disabled account, locked,
     * expired — through the common parent.
     *
     * The recorded detail names the exception class, not the submitted password
     * and not which of the two was wrong. Distinguishing "no such account" from
     * "wrong password" in a durable, administrator-readable log is the same
     * account-enumeration leak that {@code AppUserDetailsService} avoids by
     * throwing one deliberately vague message.
     */
    @EventListener
    public void onAuthenticationFailure(AbstractAuthenticationFailureEvent event) {
        String attempted = event.getAuthentication() == null ? null : event.getAuthentication().getName();

        securityEvents.recordFromContext(SecurityEventType.LOGIN_FAILURE, attempted, null,
                event.getException().getClass().getSimpleName());
    }

    /**
     * Every refusal, whether it came from a filter rule or from an ABAC
     * expression on a controller method.
     *
     * This is the event that makes a permission problem diagnosable. Without it
     * the only trace of a 403 is the client's own report of one, and "it says I
     * am not allowed" is not enough to tell an overly tight rule from a caller
     * genuinely reaching for someone else's order.
     */
    @EventListener
    public void onAuthorizationDenied(AuthorizationDeniedEvent<?> event) {
        Object authentication = event.getAuthentication() == null ? null : event.getAuthentication().get();
        String principal = authentication instanceof org.springframework.security.core.Authentication auth
                ? auth.getName()
                : null;

        securityEvents.recordFromContext(SecurityEventType.ACCESS_DENIED, principal, null,
                "Refused by " + describe(event));
    }

    /**
     * The decision object's own description, which for a method-security denial
     * names the expression that refused. Guarded because the shape of that object
     * is not part of any contract.
     */
    private String describe(AuthorizationDeniedEvent<?> event) {
        try {
            return String.valueOf(event.getAuthorizationResult());
        } catch (RuntimeException e) {
            return "an authorization rule";
        }
    }
}
