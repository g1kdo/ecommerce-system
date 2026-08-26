package rw.smart.ecommerce.security.oauth2;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfigurationSource;

/**
 * The Google sign-in chain, present only when Google is actually configured.
 *
 * <h2>Why this is conditional, and conditional on a property</h2>
 *
 * The OAuth2 client auto-configuration registers a
 * {@link ClientRegistrationRepository} only when a registration's client id and
 * secret are set, and calling {@code oauth2Login()} without that bean fails the
 * context refresh. So a checkout with no Google credentials — every test run,
 * and any deployment that does not want social sign-in — needs this chain to
 * simply not exist.
 *
 * The obvious guard, {@code @ConditionalOnBean(ClientRegistrationRepository)},
 * is the wrong one and would fail silently. Auto-configurations are processed
 * after user configurations, so at the moment this class is evaluated that bean
 * has not been registered yet: the condition would be false even with Google
 * fully configured, and the chain would never appear. Conditioning on the
 * property tests the same fact at a point where the answer is already known.
 *
 * <h2>Why it needs a session when the rest of the API does not</h2>
 *
 * The authorization-code flow is a redirect out to Google and back. Between
 * those two requests the server has to remember the authorization request it
 * sent, including the {@code state} value whose entire purpose is to be compared
 * on return — that comparison is what stops an attacker from feeding the
 * application an authorization code obtained elsewhere. Something has to hold it
 * across the round trip, and the session is that something.
 *
 * Which is also why CSRF protection stays on here and not on the API chain: this
 * is the one part of the application where a browser carries a cookie the server
 * trusts. The session is invalidated the moment the handshake completes — see
 * {@link OAuth2LoginSuccessHandler}.
 */
@Configuration
@ConditionalOnProperty(name = "spring.security.oauth2.client.registration.google.client-id")
@RequiredArgsConstructor
public class OAuth2SecurityConfig {

    private final CustomOAuth2UserService oauth2UserService;
    private final CustomOidcUserService oidcUserService;
    private final OAuth2LoginSuccessHandler successHandler;
    private final OAuth2LoginFailureHandler failureHandler;
    private final CorsConfigurationSource corsConfigurationSource;

    /**
     * Ordered between the CSRF-form demo chain (1) and the catch-all API chain,
     * so the handshake paths are claimed before {@code anyRequest} swallows them.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain oauth2LoginFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/oauth2/**", "/login/oauth2/**")
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                // Left at its default, which is on. See the class notes: the
                // state parameter is only meaningful if the session holding it
                // is not itself forgeable.
                .csrf(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                // The handshake has to be reachable by someone who is, by
                // definition, not yet authenticated.
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .oauth2Login(oauth2 -> oauth2
                        // Both, and the OIDC one is the one Google actually uses.
                        //
                        // The `google` registration requests the `openid` scope,
                        // which makes the flow OpenID Connect - and Spring
                        // Security then consults oidcUserService and ignores
                        // userService completely. Registering only the latter
                        // left the default OidcUserService in place: no local
                        // account was ever resolved, and the success handler was
                        // handed a DefaultOidcUser it could do nothing with,
                        // after the authentication had already been stored in
                        // the session.
                        .userInfoEndpoint(userInfo -> userInfo
                                .userService(oauth2UserService)
                                .oidcUserService(oidcUserService))
                        .successHandler(successHandler)
                        .failureHandler(failureHandler));

        return http.build();
    }
}
