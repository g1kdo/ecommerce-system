package rw.smart.ecommerce.security.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the limiter, and — more to the point — registers it in the right
 * place.
 *
 * <h2>Ordering</h2>
 *
 * {@code SecurityFilterProperties.DEFAULT_FILTER_ORDER} is {@code -100}, the
 * position Spring Boot gives the delegating filter proxy that fronts every
 * {@code SecurityFilterChain} in this application — the session chain, the OAuth2
 * chain, the web UI chain and the API chain alike. Registering at
 * {@code -110} puts the limiter ahead of all four, which is the entire point: a
 * refused request must cost a map lookup and a CAS, not a session lookup, a
 * BCrypt verification and an authorisation evaluation.
 *
 * The constant is referenced rather than the literal {@code -110} written out,
 * so that if a future Boot release moves the security chain the limiter moves
 * with it instead of silently ending up behind it. (Boot 4 already moved this
 * constant once, from {@code SecurityProperties} to this class.)
 *
 * <h2>Why the filter is a plain object and not a {@code @Component}</h2>
 *
 * A servlet {@code Filter} that is also a bean is picked up by Boot's
 * {@code ServletContextInitializer} scan and registered automatically, mapped to
 * {@code /*} at the default order. It would then run <em>twice</em> — once from
 * that automatic registration and once from this explicit one — which for a rate
 * limiter means every request spends two tokens and every configured limit is
 * silently halved. Constructing it here keeps exactly one registration.
 *
 * <h2>Dispatcher types</h2>
 *
 * {@code REQUEST} only, left at the {@code FilterRegistrationBean} default and
 * stated here because the default is load-bearing. Since Spring Security 6 the
 * filter chain also runs on {@code ERROR} dispatches, so a 404 is re-dispatched
 * to {@code /error} and passes through the chain a second time. Including
 * {@code ERROR} here would charge a token for the original request and another
 * for rendering its error page — halving the effective limit for any client
 * hitting a wrong URL, which is the same client the limiter is most likely to be
 * interested in.
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    /** Ten places ahead of the security chain. */
    static final int RATE_LIMIT_FILTER_ORDER = SecurityFilterProperties.DEFAULT_FILTER_ORDER - 10;

    @Bean
    public FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(
            RateLimitRegistry registry, RateLimitProperties properties, ObjectMapper objectMapper) {

        FilterRegistrationBean<RateLimitFilter> registration =
                new FilterRegistrationBean<>(new RateLimitFilter(registry, properties, objectMapper));

        registration.addUrlPatterns("/*");
        registration.setOrder(RATE_LIMIT_FILTER_ORDER);
        registration.setName("rateLimitFilter");

        if (properties.isEnabled()) {
            log.info("Rate limiting enabled at filter order {}; tiers: {}",
                    RATE_LIMIT_FILTER_ORDER, properties.getTiers().keySet());
        } else {
            // Registered but inert — the filter's shouldNotFilter returns true.
            // Registering it anyway means enabling the limiter is a property
            // change rather than a change in which beans exist.
            log.warn("Rate limiting is DISABLED (app.ratelimit.enabled=false)");
        }

        return registration;
    }
}
