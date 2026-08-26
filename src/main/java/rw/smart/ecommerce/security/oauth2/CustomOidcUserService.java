package rw.smart.ecommerce.security.oauth2;

import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import rw.smart.ecommerce.security.AppUserPrincipal;

/**
 * Maps a Google account to a local user over OpenID Connect.
 *
 * <h2>Why this exists separately from {@link CustomOAuth2UserService}</h2>
 *
 * They are not interchangeable, and assuming they were is what broke Google
 * sign-in. Requesting the {@code openid} scope — which the {@code google}
 * registration does by default — makes the flow OIDC, and Spring Security then
 * consults {@code oidcUserService} and ignores {@code userService} entirely. With
 * only the latter registered, the default {@code OidcUserService} ran instead,
 * no local account was ever resolved, and the success handler was handed a
 * {@code DefaultOidcUser} it could do nothing with.
 *
 * Both services now end at {@link OAuth2AccountMapper}, so there is one
 * definition of what linking an account means regardless of which flow arrives.
 */
@Service
@RequiredArgsConstructor
public class CustomOidcUserService extends OidcUserService {

    private final OAuth2AccountMapper accountMapper;

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        // super fetches the user-info and validates the id token. Everything this
        // class adds happens to the result, so none of that verification is
        // skipped or reimplemented.
        OidcUser oidcUser = super.loadUser(userRequest);

        AppUserPrincipal principal = accountMapper.resolve(
                userRequest.getClientRegistration().getRegistrationId(),
                oidcUser.getClaims());

        return new OidcUserPrincipal(principal, oidcUser);
    }
}
