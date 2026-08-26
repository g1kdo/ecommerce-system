package rw.smart.ecommerce.security.oauth2;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;
import rw.smart.ecommerce.security.AppUserPrincipal;

import java.util.Collection;
import java.util.Map;

/**
 * An {@link OAuth2User} that is also, underneath, the application's own
 * principal.
 *
 * The OAuth2 login filter insists on an {@code OAuth2User}, while every ABAC
 * rule in this codebase reads {@code authentication.principal.id} off an
 * {@link AppUserPrincipal}. Rather than teach the rules about a second principal
 * type — and risk one of them quietly not applying to Google sessions — the
 * provider's answer is wrapped around the real principal, and the success
 * handler unwraps it to mint the same tokens a password login produces.
 *
 * The raw attributes are kept because {@code OAuth2User} promises them. Nothing
 * in this application authorises on them: they are the provider's description of
 * a person, not this system's record of an account.
 */
public class OAuth2UserPrincipal implements OAuth2User, LocalPrincipalHolder {

    private final AppUserPrincipal principal;
    private final Map<String, Object> attributes;

    public OAuth2UserPrincipal(AppUserPrincipal principal, Map<String, Object> attributes) {
        this.principal = principal;
        this.attributes = Map.copyOf(attributes);
    }

    @Override
    public AppUserPrincipal delegate() {
        return principal;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    /** The local account's authorities, never anything the provider suggested. */
    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return principal.getAuthorities();
    }

    /** The local e-mail, so {@code authentication.getName()} means the same thing on every chain. */
    @Override
    public String getName() {
        return principal.getEmail();
    }
}
