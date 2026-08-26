package rw.smart.ecommerce.security.oauth2;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import rw.smart.ecommerce.security.AppUserPrincipal;

import java.util.Collection;
import java.util.Map;

/**
 * The OpenID Connect counterpart to {@link OAuth2UserPrincipal}.
 *
 * Google is reached over OIDC, so the login filter produces an {@link OidcUser}
 * and nothing else will satisfy it. The id token and user-info are carried
 * through unchanged because the contract promises them; this application
 * authorises on none of it.
 *
 * The authorities and the name come from the <em>local</em> account, not from
 * the provider. A provider describes a person; it does not get to say what they
 * may do here.
 */
public class OidcUserPrincipal implements OidcUser, LocalPrincipalHolder {

    private final AppUserPrincipal principal;
    private final OidcIdToken idToken;
    private final OidcUserInfo userInfo;
    private final Map<String, Object> claims;

    public OidcUserPrincipal(AppUserPrincipal principal, OidcUser delegate) {
        this.principal = principal;
        this.idToken = delegate.getIdToken();
        this.userInfo = delegate.getUserInfo();
        this.claims = Map.copyOf(delegate.getClaims());
    }

    @Override
    public AppUserPrincipal delegate() {
        return principal;
    }

    @Override
    public Map<String, Object> getClaims() {
        return claims;
    }

    @Override
    public OidcUserInfo getUserInfo() {
        return userInfo;
    }

    @Override
    public OidcIdToken getIdToken() {
        return idToken;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return claims;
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
