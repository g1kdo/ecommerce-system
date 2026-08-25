package rw.smart.ecommerce.security.audit;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.stereotype.Repository;
import rw.smart.ecommerce.config.MongoSettings;
import rw.smart.ecommerce.utils.BsonValues;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Append-only store for security events, written directly against
 * {@code mongodb-driver-sync} — the same approach as {@code AccessLogRepository},
 * because the project depends on the driver rather than on
 * {@code spring-boot-starter-data-mongodb} and there is no auto-configuration to
 * inherit.
 */
@Slf4j
@Repository
public class SecurityEventRepository {

    static final String ID = "_id";
    static final String TIMESTAMP = "timestamp";
    static final String TYPE = "type";
    static final String PRINCIPAL = "principal";
    static final String ROLE = "role";
    static final String REQUEST_PATH = "requestPath";
    static final String HTTP_METHOD = "httpMethod";
    static final String CLIENT_IP = "clientIp";
    static final String USER_AGENT = "userAgent";
    static final String DETAIL = "detail";
    static final String OUTCOME = "outcome";

    /**
     * Security events are evidence, and evidence has a shelf life. Ninety days
     * covers any realistic investigation while keeping the collection from
     * growing without bound — a log nobody prunes eventually becomes a log
     * nobody can query.
     */
    private static final Duration RETENTION = Duration.ofDays(90);

    private final MongoDatabase database;
    private final String collectionName;

    public SecurityEventRepository(MongoDatabase database, MongoSettings settings) {
        this.database = database;
        this.collectionName = settings.getSecurityEventCollection();
    }

    private MongoCollection<Document> collection() {
        return database.getCollection(collectionName);
    }

    /**
     * Three indexes, one of them a TTL index that does the pruning above without
     * a scheduled job to forget to run.
     *
     * Failure is logged rather than thrown: the document store is optional
     * infrastructure here and must not block the context from refreshing.
     */
    @PostConstruct
    void ensureIndexes() {
        try {
            collection().createIndex(Indexes.descending(TIMESTAMP),
                    new IndexOptions().expireAfter(RETENTION.toSeconds(), TimeUnit.SECONDS));
            // "Everything this account did" and "every refusal in the last hour"
            // are the two questions actually asked of this collection.
            collection().createIndex(Indexes.descending(PRINCIPAL, TIMESTAMP));
            collection().createIndex(Indexes.descending(TYPE, TIMESTAMP));
        } catch (RuntimeException e) {
            log.warn("Could not create security-event indexes: {}", e.getMessage());
        }
    }

    public void insert(SecurityEvent event) {
        Document document = new Document()
                .append(TIMESTAMP, event.getTimestamp() == null ? null : Date.from(event.getTimestamp()))
                .append(TYPE, event.getType())
                .append(PRINCIPAL, event.getPrincipal())
                .append(ROLE, event.getRole())
                .append(REQUEST_PATH, event.getRequestPath())
                .append(HTTP_METHOD, event.getHttpMethod())
                .append(CLIENT_IP, event.getClientIp())
                .append(USER_AGENT, event.getUserAgent())
                .append(DETAIL, event.getDetail())
                .append(OUTCOME, event.getOutcome());

        collection().insertOne(document);
    }

    public List<SecurityEvent> findRecent(int limit) {
        return read(collection().find().sort(Sorts.descending(TIMESTAMP)).limit(limit));
    }

    /** Everything one account did — the first query of any incident review. */
    public List<SecurityEvent> findByPrincipal(String principal, int limit) {
        return read(collection().find(Filters.eq(PRINCIPAL, principal))
                .sort(Sorts.descending(TIMESTAMP))
                .limit(limit));
    }

    /** Narrowed to one kind of event, e.g. every LOGIN_FAILURE. */
    public List<SecurityEvent> findByType(SecurityEventType type, int limit) {
        return read(collection().find(Filters.eq(TYPE, type.name()))
                .sort(Sorts.descending(TIMESTAMP))
                .limit(limit));
    }

    /** Time-range scan — the natural query shape for a log collection. */
    public List<SecurityEvent> findBetween(Instant from, Instant to, int limit) {
        return read(collection().find(Filters.and(
                        Filters.gte(TIMESTAMP, Date.from(from)),
                        Filters.lt(TIMESTAMP, Date.from(to))))
                .sort(Sorts.descending(TIMESTAMP))
                .limit(limit));
    }

    private List<SecurityEvent> read(FindIterable<Document> documents) {
        List<SecurityEvent> events = new ArrayList<>();
        for (Document document : documents) {
            SecurityEvent event = new SecurityEvent();
            Object id = document.get(ID);
            event.setId(id == null ? null : id.toString());
            event.setTimestamp(BsonValues.readInstant(document.get(TIMESTAMP)));
            event.setType(document.getString(TYPE));
            event.setPrincipal(document.getString(PRINCIPAL));
            event.setRole(document.getString(ROLE));
            event.setRequestPath(document.getString(REQUEST_PATH));
            event.setHttpMethod(document.getString(HTTP_METHOD));
            event.setClientIp(document.getString(CLIENT_IP));
            event.setUserAgent(document.getString(USER_AGENT));
            event.setDetail(document.getString(DETAIL));
            event.setOutcome(document.getString(OUTCOME));
            events.add(event);
        }
        return events;
    }
}
