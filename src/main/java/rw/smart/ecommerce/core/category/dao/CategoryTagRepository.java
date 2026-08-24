package rw.smart.ecommerce.core.category.dao;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.stereotype.Repository;
import rw.smart.ecommerce.config.MongoSettings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tags attached to categories, stored as documents.
 *
 * <h4>Why this is not a relational table</h4>
 *
 * The requirement was sub-categorisation without changing the database
 * structure, and this project already has somewhere for data of exactly this
 * shape. The split it has followed since Phase 2 is that PostgreSQL owns
 * anything that must be transactional and MongoDB owns anything whose shape is
 * open-ended: reviews, access logs, and now this. A tag list is a set of short
 * strings per category, read constantly, written by an administrator a few times
 * a year, and never part of a transaction — the same description as a review
 * summary.
 *
 * Doing it relationally would mean either a join table (two new tables with
 * migrations, for data nothing joins on) or a {@code parent_id} on
 * {@code categories}, which buys a single strict hierarchy where tags give
 * overlapping ones. A category can be both "seasonal" and "clearance"; it cannot
 * have two parents.
 *
 * <h4>One document per category</h4>
 *
 * Keyed by {@code categoryId} with a unique index, holding the whole tag array.
 * Reads are the common case and want every tag at once; writes replace the array
 * wholesale, so there is no partial-update race to reason about.
 *
 * <h4>Failure</h4>
 *
 * This store is optional infrastructure, like the rest of the MongoDB side. The
 * repository lets exceptions out; {@code CategoryTagServiceImpl} decides that an
 * unreachable server means "no tags" for reads and a reported failure for
 * writes. A category listing must not stop working because a tag lookup could
 * not be served.
 */
@Slf4j
@Repository
public class CategoryTagRepository {

    static final String ID = "_id";
    static final String CATEGORY_ID = "categoryId";
    static final String TAGS = "tags";
    static final String UPDATED_AT = "updatedAt";

    private final MongoDatabase database;
    private final String collectionName;

    public CategoryTagRepository(MongoDatabase database, MongoSettings settings) {
        this.database = database;
        this.collectionName = settings.getCategoryTagCollection();
    }

    private MongoCollection<Document> collection() {
        return database.getCollection(collectionName);
    }

    /**
     * One document per category, and a tag index for the reverse lookup — finding
     * every category carrying a tag is the query that makes tags useful as
     * sub-categories, and without the index it is a collection scan.
     */
    @PostConstruct
    void ensureIndexes() {
        try {
            collection().createIndex(Indexes.ascending(CATEGORY_ID), new IndexOptions().unique(true));
            collection().createIndex(Indexes.ascending(TAGS));
        } catch (RuntimeException e) {
            log.warn("Could not create category-tag indexes ({}); tags will still work, unindexed.", e.getMessage());
        }
    }

    public List<String> findByCategoryId(Long categoryId) {
        Document document = collection().find(Filters.eq(CATEGORY_ID, categoryId)).first();
        return document == null ? List.of() : readTags(document);
    }

    /**
     * Tags for many categories in one query.
     *
     * The reason a batch method exists at all: a catalogue page showing tags
     * against every category would otherwise issue one query per row, which is
     * the same N+1 the review summaries were batched to avoid.
     */
    public Map<Long, List<String>> findByCategoryIdIn(Collection<Long> categoryIds) {
        if (categoryIds.isEmpty()) return Map.of();

        Map<Long, List<String>> byCategory = new HashMap<>();
        collection().find(Filters.in(CATEGORY_ID, categoryIds))
                .forEach(document -> byCategory.put(document.getLong(CATEGORY_ID), readTags(document)));

        return byCategory;
    }

    /** Category ids carrying the given tag. */
    public List<Long> findCategoryIdsByTag(String tag) {
        List<Long> ids = new ArrayList<>();
        collection().find(Filters.eq(TAGS, tag))
                .forEach(document -> ids.add(document.getLong(CATEGORY_ID)));

        return ids;
    }

    /** Every tag in use, for a filter menu. */
    public List<String> findAllTags() {
        List<String> tags = new ArrayList<>();
        collection().distinct(TAGS, String.class).forEach(tags::add);

        tags.sort(String::compareTo);
        return tags;
    }

    /**
     * Replaces the whole tag list for a category, creating the document if it is
     * the first time. An empty list removes the document rather than leaving an
     * empty array behind, so "no tags" has one representation instead of two.
     */
    public void replaceTags(Long categoryId, List<String> tags) {
        if (tags.isEmpty()) {
            collection().deleteOne(Filters.eq(CATEGORY_ID, categoryId));
            return;
        }

        Document document = new Document()
                .append(CATEGORY_ID, categoryId)
                .append(TAGS, tags)
                .append(UPDATED_AT, new Date());

        collection().replaceOne(
                Filters.eq(CATEGORY_ID, categoryId), document, new ReplaceOptions().upsert(true));
    }

    /** Called when a category is deleted; the tags have nothing left to describe. */
    public long deleteByCategoryId(Long categoryId) {
        return collection().deleteOne(Filters.eq(CATEGORY_ID, categoryId)).getDeletedCount();
    }

    private List<String> readTags(Document document) {
        List<String> tags = document.getList(TAGS, String.class);
        return tags == null ? List.of() : List.copyOf(tags);
    }
}
