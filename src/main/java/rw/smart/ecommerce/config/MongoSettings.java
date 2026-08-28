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

    /**
     * The order audit trail written by the asynchronous event listeners.
     *
     * Here rather than in PostgreSQL for the same reason the access log is:
     * append-only, read by time range and by order, and of no interest to any
     * join. It is also here for a second reason specific to Phase 5 — the event
     * executor is sized on the promise that its tasks take no JDBC connection,
     * and MongoDB has its own driver pool, so this write costs the relational
     * pool nothing however saturated the event queue gets.
     */
    private String orderAuditCollection = "order_audit";

    /** Kept short so an absent server fails fast instead of stalling a request. */
    private long serverSelectionTimeoutMs = 1500;
}
