package rw.smart.ecommerce.security.mfa;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import rw.smart.ecommerce.core.user.enums.UserRole;

import java.util.List;
import java.util.Set;

/**
 * The values read off {@link EnableMultiFactorAuthentication}, as a bean.
 *
 * The annotation is metadata and cannot be injected; this is what the filter and
 * the controller actually consume. Keeping it as one immutable object means the
 * policy is resolved exactly once, at startup, rather than re-read from
 * annotation metadata on every request.
 */
@Getter
@RequiredArgsConstructor
public class MfaPolicy {

    private final List<String> protectedPaths;
    private final Set<UserRole> mandatoryForRoles;
    private final String setupUrl;
    private final String verificationUrl;

    /** True when a holder of this role must enrol rather than may. */
    public boolean isMandatoryFor(UserRole role) {
        return role != null && mandatoryForRoles.contains(role);
    }
}
