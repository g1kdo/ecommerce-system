package rw.smart.ecommerce.security.audit;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;

/**
 * Registers the bean that makes authorization denials observable.
 *
 * Spring Security publishes authentication successes and failures by itself, but
 * it publishes nothing when an authorization check refuses — not from a filter
 * rule and not from a {@code @PreAuthorize} expression — unless an
 * {@link AuthorizationEventPublisher} is present. This one line is what turns
 * every 403 in the application into an audit record.
 *
 * It is a separate configuration class rather than a method on
 * {@code SecurityConfig} so that the audit trail is switched on and off as one
 * unit, and so that the reason it exists is written next to it.
 */
@Configuration
public class SecurityAuditConfig {

    @Bean
    public AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher publisher) {
        return new SpringAuthorizationEventPublisher(publisher);
    }
}
