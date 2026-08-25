package rw.smart.ecommerce.core.category.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.core.category.dto.CategoryRequest;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryService;
import rw.smart.ecommerce.core.category.service.CategoryTagService;
import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.util.List;

@RestController
@RequestMapping("/api/v1/categories")
@Tag(name = "Categories", description = "Category listing (public) and management (admin)")
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryService categoryService;
    private final CategoryTagService categoryTagService;

    @Operation(summary = "List all categories",
            description = "Served from a 30-minute cache; categories change rarely and are read constantly.")
    @GetMapping
    public ResponseEntity<StandardResponse<List<CategoryResponse>>> findAll() {
        List<CategoryResponse> categories = categoryService.findAll();
        return ResponseEntity.ok(StandardResponse.ok(categories.size() + " category/categories retrieved", categories));
    }

    @Operation(summary = "Get a single category by id")
    @GetMapping("/{id}")
    public ResponseEntity<StandardResponse<CategoryResponse>> findById(@PathVariable Long id) {
        return ResponseEntity.ok(StandardResponse.ok("Category retrieved successfully", categoryService.findById(id)));
    }

    @Operation(summary = "Search categories with pagination (Admin and staff)",
            description = """
                    `keyword` matches the category name. Sortable by id or name. This is the
                    management view; the public listing above returns every category from a
                    single cached call and is the one a storefront should use.""")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @GetMapping("/search")
    public ResponseEntity<StandardResponse<PageResponse<CategoryResponse>>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String direction) {

        PageResponse<CategoryResponse> results = categoryService.search(keyword, page, size, sortBy, direction);
        return ResponseEntity.ok(StandardResponse.ok("Categories retrieved successfully", results));
    }

    @Operation(summary = "Create a category (Admin and staff)")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @PostMapping
    public ResponseEntity<StandardResponse<CategoryResponse>> create(@Valid @RequestBody CategoryRequest request) {
        CategoryResponse created = categoryService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(StandardResponse.created("Category created successfully", created));
    }

    @Operation(summary = "Update a category (Admin and staff)")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @PutMapping("/{id}")
    public ResponseEntity<StandardResponse<CategoryResponse>> update(
            @PathVariable Long id, @Valid @RequestBody CategoryRequest request) {

        return ResponseEntity.ok(
                StandardResponse.ok("Category updated successfully", categoryService.update(id, request)));
    }

    // ---------------- Tags (sub-categorisation) ----------------
    //
    // Tags live in MongoDB, not in a relational column, so this whole feature
    // ships without a schema change - see CategoryTagRepository for why that is
    // the right store rather than merely a convenient one. Reads degrade to an
    // empty list when the document store is unreachable; writes report failure.

    @Operation(summary = "Tags on a category",
            description = "Empty when the category has none, and also when the tag store is unreachable.")
    @GetMapping("/{id}/tags")
    public ResponseEntity<StandardResponse<List<String>>> tags(@PathVariable Long id) {
        List<String> tags = categoryTagService.findTags(id);
        return ResponseEntity.ok(StandardResponse.ok(tags.size() + " tag(s) retrieved", tags));
    }

    @Operation(summary = "Every tag in use",
            description = "The source for a filter menu, sorted alphabetically.")
    @GetMapping("/tags")
    public ResponseEntity<StandardResponse<List<String>>> allTags() {
        List<String> tags = categoryTagService.findAllTags();
        return ResponseEntity.ok(StandardResponse.ok(tags.size() + " tag(s) in use", tags));
    }

    @Operation(summary = "Categories carrying a tag",
            description = """
                    The query that makes a tag behave as a sub-category. Unlike a parent
                    column these overlap: a category can be both `seasonal` and `clearance`,
                    and appears under each.""")
    @GetMapping("/by-tag/{tag}")
    public ResponseEntity<StandardResponse<List<CategoryResponse>>> byTag(@PathVariable String tag) {
        List<CategoryResponse> categories = categoryTagService.findCategoriesByTag(tag);

        String message = categories.isEmpty()
                ? "No categories carry the tag '" + tag + "'"
                : categories.size() + " category/categories tagged '" + tag + "'";

        return ResponseEntity.ok(StandardResponse.ok(message, categories));
    }

    @Operation(summary = "Replace a category's tags (Admin and staff)",
            description = "Values are trimmed, lower-cased and de-duplicated. An empty list clears them.")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @PutMapping("/{id}/tags")
    public ResponseEntity<StandardResponse<List<String>>> replaceTags(
            @PathVariable Long id, @RequestBody List<String> tags) {

        return ResponseEntity.ok(
                StandardResponse.ok("Tags updated successfully", categoryTagService.replaceTags(id, tags)));
    }

    @Operation(summary = "Add tags to a category (Admin and staff)",
            description = "Leaves existing tags in place; adding one that is already there changes nothing.")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @PostMapping("/{id}/tags")
    public ResponseEntity<StandardResponse<List<String>>> addTags(
            @PathVariable Long id, @RequestBody List<String> tags) {

        return ResponseEntity.ok(
                StandardResponse.ok("Tags added successfully", categoryTagService.addTags(id, tags)));
    }

    @Operation(summary = "Remove one tag from a category (Admin and staff)",
            description = "Not an error when the category never had it.")
    @PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
    @DeleteMapping("/{id}/tags/{tag}")
    public ResponseEntity<StandardResponse<List<String>>> removeTag(
            @PathVariable Long id, @PathVariable String tag) {

        return ResponseEntity.ok(
                StandardResponse.ok("Tag removed successfully", categoryTagService.removeTag(id, tag)));
    }

    @Operation(summary = "Delete a category (Admin only)",
            description = "Rejected with 409 while any product still references it.")
    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/{id}")
    public ResponseEntity<StandardResponse<Void>> delete(@PathVariable Long id) {
        categoryService.delete(id);
        return ResponseEntity.ok(StandardResponse.ok("Category deleted successfully", null));
    }
}
