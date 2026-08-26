package rw.smart.ecommerce.core.product.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import rw.smart.ecommerce.core.product.enums.StockStatus;

import java.math.BigDecimal;
import java.util.List;

/**
 * The body of an HTTP {@code QUERY} against the catalogue.
 *
 * This is the shape that motivates the verb. Expressed as a query string it is
 * a keyword, a category, two price bounds, an open-ended list of tags, a stock
 * predicate and a sort spec — comfortably past the point where a URL stops being
 * a sensible container and starts being a truncation risk. As a body it is just
 * a structure.
 *
 * Every field is optional. An entirely empty request means "the whole
 * catalogue", exactly as {@link ProductFilter#empty()} does, so a client can
 * start from {@code {}} and add criteria one at a time.
 *
 * The bounds carried here are validated rather than trusted. {@code size} in
 * particular is clamped by {@code PaginationSupport} on the way through — a
 * request body has no length limit, which is precisely why an unbounded page
 * size must not be honoured just because someone asked for one.
 */
public record ProductQueryRequest(

        @Size(max = 150, message = "Keyword must not exceed 150 characters")
        String keyword,

        Long categoryId,

        /**
         * Tags are labels on a <em>category</em>, not on a product, so this
         * resolves through the document store to a set of category ids and then
         * narrows the catalogue to those. Overlapping by design: a product
         * matches if its category carries any of these.
         */
        @Size(max = 20, message = "At most 20 tags may be supplied")
        List<String> categoryTags,

        @DecimalMin(value = "0.0", message = "Minimum price cannot be negative")
        BigDecimal minPrice,

        @DecimalMin(value = "0.0", message = "Maximum price cannot be negative")
        BigDecimal maxPrice,

        StockStatus stockStatus,

        SortSpec sort,

        @Min(value = 0, message = "Page index cannot be negative")
        Integer page,

        @Min(value = 1, message = "Page size must be at least 1")
        Integer size) {

    /**
     * Sorting as a structure rather than two loose strings.
     *
     * {@code field} is checked against the catalogue's sort whitelist further
     * down; an unknown value falls back rather than reaching the database, which
     * is what stops a sort parameter from becoming an injection point.
     */
    public record SortSpec(String field, String direction) {
    }

    public static ProductQueryRequest empty() {
        return new ProductQueryRequest(null, null, null, null, null, null, null, null, null);
    }

    public boolean hasKeyword() {
        return keyword != null && !keyword.isBlank();
    }

    /** True only when at least one usable tag was supplied. */
    public boolean hasTags() {
        return categoryTags != null && categoryTags.stream().anyMatch(tag -> tag != null && !tag.isBlank());
    }

    public String sortField() {
        return sort == null ? null : sort.field();
    }

    public String sortDirection() {
        return sort == null ? null : sort.direction();
    }
}
