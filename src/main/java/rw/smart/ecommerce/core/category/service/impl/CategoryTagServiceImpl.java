package rw.smart.ecommerce.core.category.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.config.CacheConfig;
import rw.smart.ecommerce.core.category.dao.CategoryRepository;
import rw.smart.ecommerce.core.category.dao.CategoryTagRepository;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryTagService;
import rw.smart.ecommerce.utils.exceptions.DocumentStoreException;
import rw.smart.ecommerce.utils.exceptions.InvalidInputException;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tag reads degrade, tag writes do not.
 *
 * Every read below catches a document-store failure and answers "no tags". That
 * is the same bargain reviews and access logging already make: MongoDB is
 * optional infrastructure here, and a category listing that fails because a tag
 * lookup could not be served would make an optional dependency a required one.
 *
 * Writes deliberately do not catch. An administrator who tags a category and is
 * told it succeeded has to be able to believe it, so a failure there surfaces as
 * a {@link DocumentStoreException} and the caller gets a 502 telling them to try
 * again.
 *
 * <h4>Normalisation</h4>
 *
 * Tags are trimmed, lower-cased and de-duplicated on the way in. Without that,
 * "Audio", "audio" and " audio" are three sub-categories that look like one, and
 * the reverse lookup — the entire point of tagging — silently misses two thirds
 * of the matches.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CategoryTagServiceImpl implements CategoryTagService {

    /** Long enough for a readable label, short enough not to be a description. */
    private static final int MAX_TAG_LENGTH = 40;

    /** A category with more than this is not categorising anything any more. */
    private static final int MAX_TAGS_PER_CATEGORY = 20;

    private final CategoryTagRepository tagRepository;
    private final CategoryRepository categoryRepository;

    @Override
    @Cacheable(value = CacheConfig.CATEGORIES, key = "'tags:' + #categoryId")
    public List<String> findTags(Long categoryId) {
        try {
            return tagRepository.findByCategoryId(categoryId);
        } catch (RuntimeException e) {
            log.warn("Tags for category {} are unavailable: {}", categoryId, e.getMessage());
            return List.of();
        }
    }

    /** Not cached: the key would be a whole id collection, which never repeats exactly. */
    @Override
    public Map<Long, List<String>> findTags(Collection<Long> categoryIds) {
        try {
            return tagRepository.findByCategoryIdIn(categoryIds);
        } catch (RuntimeException e) {
            log.warn("Tags for {} categories are unavailable: {}", categoryIds.size(), e.getMessage());
            return Map.of();
        }
    }

    @Override
    @Cacheable(value = CacheConfig.CATEGORIES, key = "'allTags'")
    public List<String> findAllTags() {
        try {
            return tagRepository.findAllTags();
        } catch (RuntimeException e) {
            log.warn("Tag list is unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * Reads the ids from MongoDB and the categories themselves from PostgreSQL,
     * which is the shape of every cross-store query here: the document side
     * answers "which", the relational side stays the one source of truth for
     * "what".
     */
    @Override
    @Cacheable(value = CacheConfig.CATEGORIES, key = "'byTag:' + #tag")
    @Transactional(readOnly = true)
    public List<CategoryResponse> findCategoriesByTag(String tag) {
        String normalised = normalise(tag);
        if (normalised == null) throw new InvalidInputException("A tag is required.");

        List<Long> categoryIds;
        try {
            categoryIds = tagRepository.findCategoryIdsByTag(normalised);
        } catch (RuntimeException e) {
            log.warn("Lookup by tag '{}' is unavailable: {}", normalised, e.getMessage());
            return List.of();
        }

        if (categoryIds.isEmpty()) return List.of();

        // findAllById rather than a loop: one statement, and it quietly drops any
        // id whose category has since been deleted - which is exactly right,
        // because the tag documents carry no foreign key to enforce that.
        return categoryRepository.findAllById(categoryIds).stream()
                .map(CategoryResponse::from)
                .toList();
    }

    @Override
    @CacheEvict(value = CacheConfig.CATEGORIES, allEntries = true)
    @Transactional(readOnly = true)
    public List<String> replaceTags(Long categoryId, List<String> tags) {
        requireCategory(categoryId);

        List<String> cleaned = normaliseAll(tags);
        write(() -> tagRepository.replaceTags(categoryId, cleaned));

        return cleaned;
    }

    @Override
    @CacheEvict(value = CacheConfig.CATEGORIES, allEntries = true)
    @Transactional(readOnly = true)
    public List<String> addTags(Long categoryId, List<String> tags) {
        requireCategory(categoryId);

        Set<String> merged = new LinkedHashSet<>(readForWrite(categoryId));
        merged.addAll(normaliseAll(tags));

        List<String> combined = bounded(List.copyOf(merged));
        write(() -> tagRepository.replaceTags(categoryId, combined));

        return combined;
    }

    @Override
    @CacheEvict(value = CacheConfig.CATEGORIES, allEntries = true)
    @Transactional(readOnly = true)
    public List<String> removeTag(Long categoryId, String tag) {
        requireCategory(categoryId);

        String normalised = normalise(tag);
        List<String> remaining = readForWrite(categoryId).stream()
                .filter(existing -> !existing.equals(normalised))
                .toList();

        write(() -> tagRepository.replaceTags(categoryId, remaining));

        return remaining;
    }

    /**
     * A read on the write path, which must not degrade to an empty list the way
     * {@link #findTags(Long)} does — silently treating an unreachable store as
     * "no tags here" would turn an add into a replace and delete the lot.
     */
    private List<String> readForWrite(Long categoryId) {
        try {
            return tagRepository.findByCategoryId(categoryId);
        } catch (RuntimeException e) {
            throw new DocumentStoreException(
                    "Could not read the existing tags for category " + categoryId, e);
        }
    }

    private void write(Runnable write) {
        try {
            write.run();
        } catch (RuntimeException e) {
            log.warn("Category tag write failed: {}", e.getMessage());
            throw new DocumentStoreException("Tags could not be saved. Please try again.", e);
        }
    }

    /** Tags describe a category, so there has to be one. */
    private void requireCategory(Long categoryId) {
        if (!categoryRepository.existsById(categoryId))
            throw ResourceNotFoundException.of("Category", categoryId);
    }

    private List<String> normaliseAll(List<String> tags) {
        if (tags == null) return List.of();

        Set<String> cleaned = new LinkedHashSet<>();
        for (String tag : tags) {
            String normalised = normalise(tag);
            if (normalised != null) cleaned.add(normalised);
        }
        return bounded(List.copyOf(cleaned));
    }

    private List<String> bounded(List<String> tags) {
        if (tags.size() <= MAX_TAGS_PER_CATEGORY) return tags;

        throw new InvalidInputException(
                "A category cannot carry more than " + MAX_TAGS_PER_CATEGORY + " tags; got " + tags.size() + ".");
    }

    /** Null for anything that is not a usable tag, so callers can skip it. */
    private String normalise(String tag) {
        if (tag == null) return null;

        String trimmed = tag.trim().toLowerCase();
        if (trimmed.isEmpty()) return null;

        if (trimmed.length() > MAX_TAG_LENGTH)
            throw new InvalidInputException(
                    "Tag '" + trimmed + "' exceeds " + MAX_TAG_LENGTH + " characters.");

        return trimmed;
    }
}
