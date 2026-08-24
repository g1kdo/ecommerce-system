package rw.smart.ecommerce.core.category.service;

import rw.smart.ecommerce.core.category.dto.CategoryResponse;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Sub-categorisation by tag.
 *
 * A tag is a label on a category — "seasonal", "clearance", "audio" — and a
 * category may carry several. That is the difference from a parent column: the
 * groupings overlap, so a category can belong to more than one without the
 * schema having to pick a winner.
 *
 * <h4>Reads never fail</h4>
 *
 * Tags live in MongoDB, which this application treats as optional
 * infrastructure. Every read here degrades to "no tags" when the document store
 * is unreachable, so a catalogue page renders without them rather than not at
 * all. Writes do not degrade — an administrator who tags a category and is told
 * it worked must be able to believe it.
 */
public interface CategoryTagService {

    /** Tags on one category, empty when it has none or the store is down. */
    List<String> findTags(Long categoryId);

    /** Tags for many categories in one query, for a page that shows them all. */
    Map<Long, List<String>> findTags(Collection<Long> categoryIds);

    /** Every tag in use, sorted — the source for a filter menu. */
    List<String> findAllTags();

    /**
     * The categories carrying a tag. This is the query that makes a tag behave
     * as a sub-category.
     */
    List<CategoryResponse> findCategoriesByTag(String tag);

    /**
     * Replaces a category's tags with exactly this set. Values are trimmed,
     * lower-cased and de-duplicated; an empty list clears them.
     */
    List<String> replaceTags(Long categoryId, List<String> tags);

    /** Adds to what is already there, leaving existing tags alone. */
    List<String> addTags(Long categoryId, List<String> tags);

    /** Removes one tag, and is not an error when it was not there. */
    List<String> removeTag(Long categoryId, String tag);
}
