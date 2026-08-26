package rw.smart.ecommerce.security.oauth2;

import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import rw.smart.ecommerce.security.AppUserPrincipal;

/**
 * Maps a provider account to a local user over plain OAuth2.
 *
 * Google does not take this path — its registration requests {@code openid}, so
 * it is OIDC and {@link CustomOidcUserService} handles it. This one is what any
 * non-OIDC provider added later would use, and it is registered alongside so
 * that adding such a provider is a configuration change rather than a code one.
 *
 * The mapping itself lives in {@link OAuth2AccountMapper}, shared with the OIDC
 * service so the two cannot drift.
 */
@Service
@RequiredArgsConstructor
public class CustomOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    private final DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();

    private final OAuth2AccountMapper accountMapper;

    @Override
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oauthUser = delegate.loadUser(userRequest);

        AppUserPrincipal principal = accountMapper.resolve(
                userRequest.getClientRegistration().getRegistrationId(),
                oauthUser.getAttributes());

        // The wrapper carries the application's own principal so that nothing
        // downstream can tell a provider session from a password one - which is
        // the point. The raw attributes ride along because OAuth2User promises
        // them; nothing here authorises on them.
        return new OAuth2UserPrincipal(principal, oauthUser.getAttributes());
    }
}
