package rw.smart.ecommerce.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Binds the {@code app.mongo.*} keys from the active profile. */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.mongo")
public class MongoSettings {

    private String uri = "mongodb://localhost:27017";
    private String database = "smart_ecommerce_db";
    private String reviewCollection = "reviews";
    private String accessLogCollection = "access_logs";

    /**
     * Category tags live here rather than in a relational column, which is what
     * lets sub-categorisation ship without a schema change. See
     * {@code CategoryTagRepository}.
     */
    private String categoryTagCollection = "category_tags";

    /**
     * Authentication and authorisation events. Append-only, read by time range
     * and by principal, of no interest to any join — the same shape that put the
     * access log here rather than in PostgreSQL. A TTL index on the collection
     * prunes it; see {@code SecurityEventRepository}.
     */
    private String securityEventCollection = "security_events";

    /** Kept short so an absent server fails fast instead of stalling a request. */
    private long serverSelectionTimeoutMs = 1500;
}
