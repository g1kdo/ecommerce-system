package rw.smart.ecommerce.security;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import rw.smart.ecommerce.config.http.HttpQueryRequestCondition;
import rw.smart.ecommerce.security.abac.AbacProperties;
import rw.smart.ecommerce.security.jwt.JwtAuthenticationFilter;
import rw.smart.ecommerce.security.jwt.JwtProperties;

import java.util.List;
import java.util.Map;

/**
 * Authentication and authorisation.
 *
 * {@code @EnableMethodSecurity} is the load-bearing line: it turns on the
 * pre-invocation interceptor that {@code @PreAuthorize} depends on. Without it
 * the annotation compiles, reads correctly, and enforces nothing.
 *
 * <h2>Why there is more than one filter chain</h2>
 *
 * CSRF protection is not a setting to be switched on because it sounds safer, or
 * off because it is inconvenient. It defends against exactly one thing: a
 * credential the browser attaches to a cross-site request <em>by itself</em>.
 * This application has both kinds of surface, so it has one chain for each, and
 * the difference is visible in the configuration rather than argued about in a
 * comment.
 *
 * <ol>
 *   <li><b>{@code /api/v1/session/**}</b> — cookie-backed form login. The browser
 *       sends the session cookie unprompted, so a forged cross-site POST would
 *       arrive authenticated. CSRF tokens are <b>on</b>.</li>
 *   <li><b>{@code /oauth2/**}, {@code /login/**}</b> — the Google handshake,
 *       configured separately and only when client credentials are present.
 *       Session-backed, so CSRF is <b>on</b> there too.</li>
 *   <li><b>everything else</b> — the stateless REST and GraphQL API. Credentials
 *       travel in an {@code Authorization} header that no browser attaches on its
 *       own, so there is nothing for a forged request to ride on and a token would
 *       be ceremony, not safety. CSRF is <b>off</b>.</li>
 * </ol>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableScheduling
@EnableConfigurationProperties({CorsSettings.class, JwtProperties.class, AbacProperties.class})
@RequiredArgsConstructor
public class SecurityConfig {

    /** Paths that must stay reachable without credentials. */
    private static final String[] PUBLIC_PATHS = {
            "/",
            "/favicon.ico",
            // The error page, and it has to be here.
            //
            // Since Spring Security 6 the filter chain runs on ERROR dispatches
            // too, so a 404 or a 405 raised for a browser is re-dispatched to
            // /error and authorised all over again. Left out of this list it
            // matched anyRequest().authenticated(), and every error a signed-out
            // visitor could produce came back as "send your e-mail and password
            // using HTTP Basic authentication" instead of the error page.
            //
            // Permitting it discloses nothing: the page renders a status and a
            // path the caller already has, and deliberately no stack trace.
            "/error",
            "/actuator/health/**",
            "/actuator/info",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/graphiql/**"
    };

    /**
     * Obtaining and renewing a token cannot itself require a token. Logout is
     * deliberately absent: revoking a token means knowing which one, so it is
     * authenticated like any other call.
     */
    private static final String[] PUBLIC_AUTH_PATHS = {
            "/api/v1/auth/login",
            "/api/v1/auth/refresh"
    };

    private final RestAuthenticationEntryPoint authenticationEntryPoint;
    private final RestAccessDeniedHandler accessDeniedHandler;
    private final CorsSettings corsSettings;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    /**
     * The CSRF demonstration surface: a small, session-backed, form-authenticated
     * corner of the same application.
     *
     * It exists to make the contrast concrete rather than theoretical. A
     * {@code POST} here without the {@code X-XSRF-TOKEN} header is rejected with
     * 403 even when the session cookie is perfectly valid — which is the whole
     * point, and is what the stateless chain below has no need of.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain sessionFormFilterChain(HttpSecurity http) throws Exception {
        // The plain handler, not the XOR-masking default: the token this chain
        // hands out is read from a cookie by a script and echoed back in a
        // header, and masking would make the cookie value and the expected
        // header value differ on every request.
        CsrfTokenRequestAttributeHandler csrfRequestHandler = new CsrfTokenRequestAttributeHandler();

        http
                .securityMatcher("/api/v1/session/**")
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                // withHttpOnlyFalse so the browser script that has to echo the
                // token can read the cookie at all. That is acceptable here and
                // only here: the token is not a credential, it is evidence that
                // the request originated from a page on this origin.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(csrfRequestHandler))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(auth -> auth
                        // The bootstrap call. It is a GET, so CSRF does not guard
                        // it, and it has to be reachable before sign-in or a
                        // client could never obtain the token it needs to sign in
                        // with.
                        .requestMatchers(HttpMethod.GET, "/api/v1/session/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/session/login").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginProcessingUrl("/api/v1/session/login")
                        // 204 rather than the default redirect: this is an API
                        // surface, and a 302 to a login page no client renders is
                        // not an answer.
                        .successHandler((request, response, authentication) -> response.setStatus(204))
                        .failureHandler((request, response, exception) -> response.setStatus(401)))
                .logout(logout -> logout
                        .logoutUrl("/api/v1/session/logout")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204))
                        .deleteCookies("JSESSIONID", "XSRF-TOKEN"))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler));

        return http.build();
    }

    /**
     * The API itself: stateless, token-authenticated, no cookie anywhere.
     *
     * HTTP Basic is kept alongside the bearer token rather than replaced by it.
     * Swagger UI's Authorize dialog speaks Basic, the existing integration tests
     * authenticate with it, and dropping it would break working code to gain
     * nothing — a Basic credential is verified against the same encoder and
     * produces the same principal.
     */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    public SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                // See the class notes: no session cookie exists on this chain, so
                // there is no ambient credential for a cross-site request to
                // exploit and nothing for a CSRF token to protect.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .requestMatchers(PUBLIC_AUTH_PATHS).permitAll()
                        // Browsing the catalogue must not require an account.
                        .requestMatchers(HttpMethod.GET, "/api/v1/products/**", "/api/v1/categories/**").permitAll()
                        // The same catalogue, reached with the QUERY method. This
                        // needs its own line because the rule above is GET-only:
                        // without it the search endpoint would fall through to
                        // anyRequest().authenticated() and demand credentials to
                        // browse a shop, which is not a failure anyone would
                        // attribute to a missing matcher.
                        .requestMatchers(HttpMethod.valueOf(HttpQueryRequestCondition.METHOD),
                                "/api/v1/products/search").permitAll()
                        // GraphQL authorises per operation via @PreAuthorize on the
                        // controllers; a blanket rule here would either lock out
                        // public queries or wave admin mutations through.
                        .requestMatchers("/graphql").permitAll()
                        // Only reached when Google is NOT configured, because the
                        // OAuth2 chain claims these paths first when it exists.
                        // Without this line the handshake URL falls through to
                        // anyRequest().authenticated() and answers "send your
                        // e-mail and password using HTTP Basic authentication" -
                        // a reply with nothing to do with what was clicked.
                        // Permitting it yields a plain 404, which is the truth:
                        // the endpoint does not exist in this deployment.
                        .requestMatchers("/oauth2/**", "/login/oauth2/**").permitAll()
                        .anyRequest().authenticated())
                // Both handlers exist to keep the browser out of the way and to
                // make filter-level failures look like every other error the API
                // returns. See RestAuthenticationEntryPoint for why the
                // WWW-Authenticate challenge is deliberately not sent.
                // Before the Basic filter, not after: a request carrying a bearer
                // token should be resolved by the token, and only a request
                // without one falls through to Basic. The filter never rejects
                // anything by itself - see JwtAuthenticationFilter for why that
                // matters on a chain with public endpoints.
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .httpBasic(basic -> basic.authenticationEntryPoint(authenticationEntryPoint))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler));

        return http.build();
    }

    /**
     * Widens the request firewall by exactly one method.
     *
     * {@code StrictHttpFirewall} rejects any verb outside a fixed allow-list
     * before the filter chain runs at all — a {@code QUERY} request was answered
     * with a bare 400 and never reached a handler, which looks like a mapping
     * bug and is not one. That check is doing its job: an unrecognised method is
     * a common probe, and letting arbitrary verbs through to the dispatcher is
     * how request smuggling and verb-tampering bypasses start.
     *
     * So the allow-list is extended rather than switched off. The seven names
     * below are the firewall's own defaults; {@code QUERY} is the eighth and the
     * only addition.
     *
     * Two things are deliberately <em>not</em> done here.
     * {@code setUnsafeAllowAnyHttpMethod()} would remove the check entirely and
     * is named for what it is. And {@code TRACE} stays absent, exactly as it is
     * by default: it reflects the request back, including headers the browser
     * attached itself, which is the basis of cross-site tracing.
     */
    @Bean
    public HttpFirewall httpFirewall() {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.setAllowedHttpMethods(List.of(
                HttpMethod.GET.name(),
                HttpMethod.HEAD.name(),
                HttpMethod.POST.name(),
                HttpMethod.PUT.name(),
                HttpMethod.PATCH.name(),
                HttpMethod.DELETE.name(),
                HttpMethod.OPTIONS.name(),
                HttpQueryRequestCondition.METHOD));
        return firewall;
    }

    /**
     * One source shared by every chain. Origins are enumerated per profile — see
     * {@link CorsSettings} for why a wildcard stops being an option the moment
     * credentials are allowed.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(corsSettings.getAllowedOrigins());
        configuration.setAllowedMethods(corsSettings.getAllowedMethods());
        configuration.setAllowedHeaders(corsSettings.getAllowedHeaders());
        configuration.setExposedHeaders(corsSettings.getExposedHeaders());
        configuration.setAllowCredentials(corsSettings.isAllowCredentials());
        configuration.setMaxAge(corsSettings.getMaxAgeSeconds());

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    /**
     * Exposed so the login endpoint can verify a password through the same
     * provider chain every other authenticated request uses. Assembling an
     * {@code AuthenticationProvider} by hand there would create a second place
     * where the encoder and the user lookup are wired together, and the two would
     * eventually disagree.
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    /**
     * BCrypt for everything written from now on, with the Phase 1 SHA-256 format
     * still readable so existing accounts are not locked out overnight.
     *
     * The stored value carries its own {@code {id}} prefix, which is what makes
     * the next algorithm change a one-line edit rather than a migration.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        String encodingId = "bcrypt";

        Map<String, PasswordEncoder> encoders = Map.of(
                encodingId, new BCryptPasswordEncoder(),
                "sha256", new LegacySha256PasswordEncoder());

        DelegatingPasswordEncoder encoder = new DelegatingPasswordEncoder(encodingId, encoders);
        // Rows written before the migration script ran carry no prefix at all;
        // read them as SHA-256 rather than throwing on login.
        encoder.setDefaultPasswordEncoderForMatches(new LegacySha256PasswordEncoder());
        return encoder;
    }
}
