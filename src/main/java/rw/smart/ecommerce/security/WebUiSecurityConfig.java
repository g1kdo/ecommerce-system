package rw.smart.ecommerce.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import rw.smart.ecommerce.security.mfa.EnableMultiFactorAuthentication;
import rw.smart.ecommerce.security.mfa.MfaAuthenticationFilter;

/**
 * The browser-facing chain: Thymeleaf pages, form login, and the second factor.
 *
 * <h2>Why this cannot share the API's chain</h2>
 *
 * The API is stateless by design, and the second factor is a fact about a
 * <em>session</em> — "this session has presented a code". There is nowhere to
 * record that without a session, so the two surfaces need different
 * configurations, not different rules inside one.
 *
 * Having a session back this chain also brings CSRF protection with it, and that
 * is not incidental. Every form on these pages is a state-changing POST
 * authenticated by a cookie the browser attaches on its own — the exact
 * condition CSRF exists for. It is left at its default, which is on.
 *
 * <h2>Ordering</h2>
 *
 * Between the OAuth2 handshake chain (2) and the catch-all API chain, so the UI
 * paths are claimed before {@code anyRequest} in the API chain swallows them.
 * The API chain sits at {@code LOWEST_PRECEDENCE} precisely to leave this room.
 *
 * <h2>Why the MFA filter is placed here and not registered globally</h2>
 *
 * A servlet filter bean would be applied to every request in the application,
 * including the JSON API, where redirecting to an HTML challenge page is not an
 * answer any client could use. It belongs to this chain alone.
 */
@Configuration
@EnableMultiFactorAuthentication
@RequiredArgsConstructor
public class WebUiSecurityConfig {

    /**
     * Every path this chain owns.
     *
     * Listed rather than given a {@code /ui/**} prefix: {@code /login} is where
     * Spring Security's own redirects point, and a sign-in page at
     * {@code /ui/login} would be a URL nobody types and every default fights.
     */
    private static final String[] UI_PATHS = {
            "/login",
            "/logout",
            "/dashboard/**",
            "/catalog/**",
            "/mfa-setup",
            "/mfa-verify",
            "/css/**",
            "/js/**"
    };

    private final MfaAuthenticationFilter mfaAuthenticationFilter;

    /**
     * The order belongs on the bean, not on the class.
     *
     * {@code @Order} on a {@code @Configuration} sequences the configuration
     * class, which has nothing to do with where its {@code SecurityFilterChain}
     * lands. Without it here this chain inherits the same lowest precedence as
     * the API's catch-all, and Spring Security refuses to start — correctly,
     * because the catch-all would have swallowed every UI path first.
     */
    @Bean
    @Order(3)
    public SecurityFilterChain webUiFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher(UI_PATHS)
                // Left at the default, which is on. See the class notes: these are
                // cookie-authenticated forms, which is the one case a CSRF token
                // is actually for.
                .csrf(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login", "/css/**", "/js/**").permitAll()
                        // The challenge pages are authenticated but must sit
                        // outside what the MFA filter guards - a second factor
                        // behind the second factor is a redirect loop.
                        .requestMatchers("/mfa-setup", "/mfa-verify").authenticated()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login")
                        .loginProcessingUrl("/login")
                        // Not sendRedirect to a fixed page: Spring Security's saved
                        // request already knows where the user was going before
                        // being bounced to sign in, and honouring it is the
                        // difference between a bookmark working and not.
                        .defaultSuccessUrl("/dashboard", false)
                        .failureUrl("/login?error")
                        .permitAll())
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/login?logout")
                        // The MFA flag lives in the session, so invalidating it is
                        // what makes signing out actually clear the second factor
                        // rather than leaving it satisfied for the next person at
                        // the same browser.
                        .invalidateHttpSession(true)
                        .deleteCookies("JSESSIONID")
                        .permitAll())
                // After authentication has been established and before the request
                // reaches a handler: it needs to know who the caller is, and it
                // must act before the page it is protecting renders.
                .addFilterAfter(mfaAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
