package rw.smart.ecommerce.security.mfa;

import org.springframework.context.annotation.Import;
import rw.smart.ecommerce.core.user.enums.UserRole;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Turns on the second authentication factor.
 *
 * Shaped after {@code @EnableWebSecurity} and {@code @EnableMethodSecurity}: it
 * <em>imports</em> the infrastructure rather than decorating something. Placing
 * it on the security configuration is what registers
 * {@link MfaAuthenticationFilter} and makes the policy below take effect;
 * removing it takes the whole feature out of the application with one line, and
 * leaves nothing half-wired behind.
 *
 * <h2>Why the policy is attributes and not constants</h2>
 *
 * Which routes are sensitive, and which roles must carry a second factor, are
 * decisions about the business rather than about the code. A shop that adds a
 * refunds console has a new protected path; one that hires contractors may want
 * {@code CUSTOMER} enrolled too. Expressing that here means changing a policy in
 * the place policy is declared, instead of hunting for a constant inside a
 * filter.
 *
 * {@code UserRole[]} as an attribute type leaves the enum entirely alone —
 * annotations add nothing to it.
 *
 * <h2>The scope of the protection, stated plainly</h2>
 *
 * This guards the <b>session-backed</b> surface. It cannot guard the stateless
 * API, because "this session completed a second factor" is a fact about a
 * session and the API deliberately has none. A bearer token obtained from
 * {@code POST /api/v1/auth/login} is therefore unaffected by anything declared
 * here. Closing that properly means writing an {@code mfa} claim into the token
 * at issue time and requiring it in the authorization rules; that is not done,
 * and it is recorded as a known gap rather than implied away.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Import(MultiFactorAuthenticationConfiguration.class)
public @interface EnableMultiFactorAuthentication {

    /**
     * Routes that may not be reached until the session has completed the second
     * factor. Ant-style patterns, matched against the request path.
     */
    String[] protectedPaths() default {"/dashboard/**", "/catalog/**"};

    /**
     * Roles for which enrolment is compulsory rather than optional.
     *
     * A holder of one of these roles who has not yet enrolled is sent to
     * {@link #setupUrl()} and cannot reach a protected route until they have.
     * Everyone else is challenged only once they have enrolled voluntarily —
     * forcing a shopper to own an authenticator app before they can browse their
     * own order history would lock people out of a shop to protect an order
     * history they are already looking at.
     */
    UserRole[] mandatoryForRoles() default {UserRole.ADMIN, UserRole.STAFF};

    /** Where an authenticated but unenrolled user is sent to set up their factor. */
    String setupUrl() default "/mfa-setup";

    /** Where an enrolled user is sent to present a code. */
    String verificationUrl() default "/mfa-verify";
}
