package rw.smart.ecommerce.core.category;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import rw.smart.ecommerce.core.category.dao.CategoryTagRepository;
import rw.smart.ecommerce.core.category.dto.CategoryRequest;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryService;
import rw.smart.ecommerce.core.category.service.CategoryTagService;
import rw.smart.ecommerce.utils.exceptions.InvalidInputException;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sub-categorisation by tag, with no relational schema change behind it.
 *
 * The assertion that matters most is {@link #tagsOverlap()}: this is what a
 * {@code parent_id} column could not have done, and the reason tags were the
 * right answer to "sub-categorise without touching the database structure".
 *
 * <h4>Requires PostgreSQL and MongoDB</h4>
 *
 * Unlike the rest of the suite this one needs the document store running, since
 * that is where the tags live. The service degrades to "no tags" when MongoDB is
 * unreachable — correct behaviour in production, and it would make these tests
 * pass vacuously, so they assert on content rather than on absence.
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Category tags")
class CategoryTagTest {

    @Autowired
    private CategoryTagService tagService;

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private CategoryTagRepository tagRepository;

    private final List<Long> created = new ArrayList<>();
    private CategoryResponse audio;
    private CategoryResponse kitchen;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        audio = newCategory("Tag Audio " + tag);
        kitchen = newCategory("Tag Kitchen " + tag);
    }

    @AfterEach
    void tearDown() {
        created.forEach(id -> {
            try {
                tagRepository.deleteByCategoryId(id);
                categoryService.delete(id);
            } catch (RuntimeException ignored) {
                // Already gone, or a store that is not up; teardown must not fail
                // the run it is cleaning up after.
            }
        });
        created.clear();
    }

    @Test
    @DisplayName("tags are stored and read back")
    void tagsRoundTrip() {
        tagService.replaceTags(audio.id(), List.of("headphones", "portable"));

        assertEquals(List.of("headphones", "portable"), tagService.findTags(audio.id()));
    }

    @Test
    @DisplayName("tags are trimmed, lower-cased and de-duplicated")
    void tagsAreNormalised() {
        List<String> saved = tagService.replaceTags(audio.id(),
                List.of("  Headphones ", "HEADPHONES", "headphones", "Portable"));

        // Three of those four are the same sub-category. Left as written they
        // would be three, and the reverse lookup would find one of them.
        assertEquals(List.of("headphones", "portable"), saved);
    }

    @Test
    @DisplayName("a tag groups categories, and the groups overlap")
    void tagsOverlap() {
        tagService.replaceTags(audio.id(), List.of("clearance-" + tag, "audio-" + tag));
        tagService.replaceTags(kitchen.id(), List.of("clearance-" + tag));

        List<CategoryResponse> onClearance = tagService.findCategoriesByTag("clearance-" + tag);
        assertEquals(2, onClearance.size(), "both categories carry this tag");

        // The thing a parent_id column cannot express: Audio is in two groupings
        // at once, and neither is its "real" parent.
        assertEquals(1, tagService.findCategoriesByTag("audio-" + tag).size());
    }

    @Test
    @DisplayName("adding leaves existing tags in place")
    void addKeepsWhatWasThere() {
        tagService.replaceTags(audio.id(), List.of("headphones"));
        List<String> after = tagService.addTags(audio.id(), List.of("portable", "headphones"));

        assertEquals(List.of("headphones", "portable"), after,
                "adding a tag that is already there should change nothing about it");
    }

    @Test
    @DisplayName("removing a tag it never had is not an error")
    void removingAnAbsentTagIsFine() {
        tagService.replaceTags(audio.id(), List.of("headphones"));

        assertEquals(List.of("headphones"), tagService.removeTag(audio.id(), "never-applied"));
        assertEquals(List.of(), tagService.removeTag(audio.id(), "headphones"));
    }

    @Test
    @DisplayName("an empty list clears the tags")
    void emptyListClears() {
        tagService.replaceTags(audio.id(), List.of("headphones"));
        tagService.replaceTags(audio.id(), List.of());

        assertEquals(List.of(), tagService.findTags(audio.id()));
    }

    @Test
    @DisplayName("tags for many categories come back in one lookup")
    void batchLookup() {
        tagService.replaceTags(audio.id(), List.of("audio-" + tag));
        tagService.replaceTags(kitchen.id(), List.of("home-" + tag));

        Map<Long, List<String>> byId = tagService.findTags(List.of(audio.id(), kitchen.id()));

        assertEquals(List.of("audio-" + tag), byId.get(audio.id()));
        assertEquals(List.of("home-" + tag), byId.get(kitchen.id()));
    }

    @Test
    @DisplayName("every tag in use is listed for a filter menu")
    void allTagsAreListed() {
        tagService.replaceTags(audio.id(), List.of("zzz-" + tag));

        assertTrue(tagService.findAllTags().contains("zzz-" + tag));
    }

    @Test
    @DisplayName("tagging a category that does not exist is a 404")
    void taggingAnUnknownCategoryFails() {
        assertThrows(ResourceNotFoundException.class,
                () -> tagService.replaceTags(Long.MAX_VALUE, List.of("orphan")));
    }

    @Test
    @DisplayName("an over-long tag is rejected rather than stored")
    void overLongTagsAreRejected() {
        assertThrows(InvalidInputException.class,
                () -> tagService.replaceTags(audio.id(), List.of("x".repeat(41))));
    }

    @Test
    @DisplayName("deleting a category takes its tags with it")
    void deletingACategoryRemovesItsTags() {
        tagService.replaceTags(kitchen.id(), List.of("home-" + tag));
        Long id = kitchen.id();

        categoryService.delete(id);
        created.remove(id);

        assertEquals(List.of(), tagRepository.findByCategoryId(id),
                "the tag document has no foreign key, so it has to be cleaned up explicitly");
    }

    private CategoryResponse newCategory(String name) {
        CategoryResponse category = categoryService.create(new CategoryRequest(name, "Created by CategoryTagTest"));
        created.add(category.id());
        return category;
    }
}
