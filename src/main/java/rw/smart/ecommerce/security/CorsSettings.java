package rw.smart.ecommerce.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Binds the {@code app.cors.*} keys from the active profile.
 *
 * Origins are enumerated per profile rather than defaulted to {@code *}. A
 * wildcard origin is rejected outright by the specification once credentials are
 * allowed, and quietly accepting every origin in front of the cookie-bearing
 * form chain is precisely what makes a CSRF token pointless.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.cors")
public class CorsSettings {

    private List<String> allowedOrigins = List.of("http://localhost:3000");

    private List<String> allowedMethods = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    private List<String> allowedHeaders =
            List.of("Authorization", "Content-Type", "Accept", "X-Requested-With", "X-XSRF-TOKEN");

    /**
     * Headers a browser script is permitted to read off the response. Without
     * {@code Authorization} listed here a front end cannot pick up a refreshed
     * token, because the browser hides every header it was not told to expose.
     */
    private List<String> exposedHeaders = List.of("Authorization", "Content-Disposition");

    /** Required by the session-backed CSRF demonstration chain, which needs its cookie. */
    private boolean allowCredentials = true;

    /** How long a browser may cache the preflight result, in seconds. */
    private long maxAgeSeconds = 3600;
}
