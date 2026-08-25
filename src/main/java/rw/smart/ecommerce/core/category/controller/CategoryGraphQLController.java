package rw.smart.ecommerce.core.category.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import rw.smart.ecommerce.core.category.dto.CategoryRequest;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryService;
import rw.smart.ecommerce.core.category.service.CategoryTagService;
import rw.smart.ecommerce.utils.response.PageResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** GraphQL entry points for categories. */
@Controller
@RequiredArgsConstructor
public class CategoryGraphQLController {

    private final CategoryService categoryService;
    private final CategoryTagService categoryTagService;

    @QueryMapping
    public List<CategoryResponse> categories() {
        return categoryService.findAll();
    }

    @QueryMapping
    public CategoryResponse category(@Argument Long id) {
        return categoryService.findById(id);
    }

    /**
     * Management view. The public {@code categories} query above stays as it is:
     * it serves storefront navigation from one cached call, and paging it would
     * defeat that.
     */
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @QueryMapping
    public PageResponse<CategoryResponse> searchCategories(@Argument String keyword,
                                                           @Argument Integer page,
                                                           @Argument Integer size,
                                                           @Argument String sortBy,
                                                           @Argument String direction) {

        return categoryService.search(keyword, page, size, sortBy, direction);
    }

    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @MutationMapping
    public CategoryResponse createCategory(@Argument @Valid CategoryRequest input) {
        return categoryService.create(input);
    }

    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @MutationMapping
    public CategoryResponse updateCategory(@Argument Long id, @Argument @Valid CategoryRequest input) {
        return categoryService.update(id, input);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @MutationMapping
    public boolean deleteCategory(@Argument Long id) {
        categoryService.delete(id);
        return true;
    }
    /**
     * Tags for every category in the selection, in one query.
     *
     * {@code @BatchMapping} rather than {@code @SchemaMapping} for the same
     * reason {@code Product.reviewSummary} uses it: GraphQL resolves fields per
     * object, so a page of twenty categories would otherwise ask the document
     * store twenty times. This collects them and answers with one
     * {@code $in} lookup.
     *
     * The map is filled for every requested category, including the ones with no
     * tags — a batch mapping that omits a key leaves that field null, and the
     * schema declares it non-null.
     */
    @BatchMapping(typeName = "Category", field = "tags")
    public Map<CategoryResponse, List<String>> tags(List<CategoryResponse> categories) {
        Map<Long, List<String>> byId = categoryTagService.findTags(
                categories.stream().map(CategoryResponse::id).toList());

        Map<CategoryResponse, List<String>> resolved = new LinkedHashMap<>();
        categories.forEach(category -> resolved.put(category, byId.getOrDefault(category.id(), List.of())));

        return resolved;
    }

    @QueryMapping
    public List<CategoryResponse> categoriesByTag(@Argument String tag) {
        return categoryTagService.findCategoriesByTag(tag);
    }

    @QueryMapping
    public List<String> categoryTags() {
        return categoryTagService.findAllTags();
    }

    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @MutationMapping
    public List<String> setCategoryTags(@Argument Long id, @Argument List<String> tags) {
        return categoryTagService.replaceTags(id, tags);
    }

    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @MutationMapping
    public List<String> addCategoryTags(@Argument Long id, @Argument List<String> tags) {
        return categoryTagService.addTags(id, tags);
    }

    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @MutationMapping
    public List<String> removeCategoryTag(@Argument Long id, @Argument String tag) {
        return categoryTagService.removeTag(id, tag);
    }
}
