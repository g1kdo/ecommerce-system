package rw.smart.ecommerce.security;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import rw.smart.ecommerce.core.user.enums.AuthProvider;
import rw.smart.ecommerce.core.user.enums.UserRole;
import rw.smart.ecommerce.core.user.model.User;

import java.util.Collection;
import java.util.List;

/**
 * The authenticated caller, as the rest of the application sees it.
 *
 * Spring Security's own {@code User} implementation carries a username and
 * nothing else useful here. Every ABAC rule in this codebase compares a resource
 * owner to the caller — {@code order.user.id == principal.id} — and with only a
 * username in hand each of those comparisons would first have to translate an
 * e-mail address into an id against the database. That is an extra query per
 * authorization decision, on the hot path, to recover something the login
 * already knew.
 *
 * So the id is carried on the principal instead, which is also what makes
 * {@code authentication.principal.id} resolve inside a {@code @PreAuthorize}
 * expression.
 *
 * Accessors are written out rather than generated: {@code getUsername()} must
 * return the e-mail, and a generated getter over a same-named field would be a
 * trap for the next reader.
 */
public class AppUserPrincipal implements UserDetails, CredentialsContainer {

    private final Long id;
    private final String email;
    private final UserRole role;
    private final AuthProvider authProvider;
    private final boolean enabled;

    private String password;

    public AppUserPrincipal(Long id, String email, String password,
                            UserRole role, AuthProvider authProvider, boolean enabled) {
        this.id = id;
        this.email = email;
        this.password = password;
        this.role = role;
        this.authProvider = authProvider;
        this.enabled = enabled;
    }

    /** Builds the principal from a persisted account. */
    public static AppUserPrincipal from(User user) {
        return new AppUserPrincipal(
                user.getId(),
                user.getEmail(),
                user.getPasswordHash(),
                user.getRole(),
                user.getAuthProvider(),
                user.isEnabled());
    }

    /**
     * The same principal with a freshly encoded password, used by the hash
     * upgrade path in {@link AppUserDetailsService#updatePassword}.
     */
    public AppUserPrincipal withPassword(String newPassword) {
        return new AppUserPrincipal(id, email, newPassword, role, authProvider, enabled);
    }

    /** Read by the ABAC rules as {@code authentication.principal.id}. */
    public Long getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public UserRole getRole() {
        return role;
    }

    public AuthProvider getAuthProvider() {
        return authProvider;
    }

    /**
     * The {@code ROLE_} prefix is added here so {@code hasRole('ADMIN')} matches,
     * which is what keeps {@link UserRole} a plain enum with no naming
     * convention baked into it.
     */
    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() {
        return password;
    }

    /** E-mail is the canonical login, so it is what {@code authentication.getName()} returns. */
    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Called by {@code ProviderManager} once authentication has succeeded. It
     * matters here because this principal then sits in the security context for
     * the life of the request — without erasing, the BCrypt hash would be held
     * in memory behind every authenticated call for no reason.
     */
    @Override
    public void eraseCredentials() {
        this.password = null;
    }
}
