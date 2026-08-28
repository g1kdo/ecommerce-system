package rw.smart.ecommerce.core.audit.dao;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.stereotype.Repository;
import rw.smart.ecommerce.config.MongoSettings;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Append-only audit trail for order lifecycle events.
 *
 * Written only from the asynchronous listeners, so every call here is already
 * off the request thread. Nothing in this class retries or buffers: the caller
 * decides what a failed audit write means, and it does so where it has the
 * context to decide — see {@code OrderAuditListener}.
 */
@Slf4j
@Repository
public class OrderAuditRepository {

    static final String ID = "_id";
    static final String TIMESTAMP = "timestamp";
    static final String EVENT_TYPE = "eventType";
    static final String ORDER_ID = "orderId";
    static final String USER_ID = "userId";
    static final String DETAIL = "detail";

    private final MongoDatabase database;
    private final String collectionName;

    public OrderAuditRepository(MongoDatabase database, MongoSettings settings) {
        this.database = database;
        this.collectionName = settings.getOrderAuditCollection();
    }

    private MongoCollection<Document> collection() {
        return database.getCollection(collectionName);
    }

    /**
     * The trail is read two ways — "what happened recently" and "what happened to
     * this order" — so both get an index. Without the second, reconstructing one
     * order's history is a collection scan, which is exactly the query anyone
     * asks an audit trail when something has gone wrong.
     */
    @PostConstruct
    void ensureIndexes() {
        try {
            collection().createIndex(Indexes.descending(TIMESTAMP));
            collection().createIndex(Indexes.compoundIndex(
                    Indexes.ascending(ORDER_ID), Indexes.descending(TIMESTAMP)));
        } catch (RuntimeException e) {
            log.warn("Could not create order-audit indexes: {}", e.getMessage());
        }
    }

    public void insert(String eventType, Long orderId, Long userId, Instant at, Map<String, Object> detail) {
        collection().insertOne(new Document()
                .append(TIMESTAMP, at == null ? null : Date.from(at))
                .append(EVENT_TYPE, eventType)
                .append(ORDER_ID, orderId)
                .append(USER_ID, userId)
                .append(DETAIL, new Document(detail)));
    }

    public List<Document> findRecent(int limit) {
        return drain(collection().find().sort(Sorts.descending(TIMESTAMP)).limit(limit));
    }

    public List<Document> findByOrder(Long orderId, int limit) {
        return drain(collection().find(Filters.eq(ORDER_ID, orderId))
                .sort(Sorts.descending(TIMESTAMP))
                .limit(limit));
    }

    private List<Document> drain(Iterable<Document> documents) {
        List<Document> results = new ArrayList<>();
        for (Document document : documents) {
            Object id = document.get(ID);
            if (id != null) document.put(ID, id.toString());
            results.add(document);
        }
        return results;
    }
}
