package rw.smart.ecommerce.core.product.dao.spec;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;
import rw.smart.ecommerce.core.inventory.model.Inventory;
import rw.smart.ecommerce.core.product.model.Product;
import rw.smart.ecommerce.core.product.dto.ProductFilter;
import rw.smart.ecommerce.core.product.dto.ProductQueryRequest;
import rw.smart.ecommerce.core.product.enums.StockStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Builds the customer catalogue's WHERE clause from whichever criteria the
 * caller supplied.
 *
 * Four optional filters would need sixteen derived query methods to cover every
 * combination; one Criteria predicate list covers them all and still produces a
 * single indexed SQL statement.
 */
public final class ProductSpecifications {

    private ProductSpecifications() {
        // utility class, no instances
    }

    public static Specification<Product> matching(ProductFilter filter) {
        return (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();

            // The category is needed by every response row; joining it here means
            // the page is built by one statement rather than one per row.
            if (Long.class != query.getResultType()) {
                root.fetch("category", JoinType.INNER);
            }

            if (filter.hasKeyword()) {
                String pattern = "%" + filter.keyword().toLowerCase().trim() + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("name")), pattern),
                        builder.like(builder.lower(root.get("sku")), pattern)));
            }

            if (filter.categoryId() != null) {
                predicates.add(builder.equal(root.get("category").get("id"), filter.categoryId()));
            }

            BigDecimal min = filter.minPrice();
            BigDecimal max = filter.maxPrice();
            if (min != null && max != null) {
                predicates.add(builder.between(root.get("price"), min, max));
            } else if (min != null) {
                predicates.add(builder.greaterThanOrEqualTo(root.get("price"), min));
            } else if (max != null) {
                predicates.add(builder.lessThanOrEqualTo(root.get("price"), max));
            }

            return predicates.isEmpty() ? builder.conjunction() : builder.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * The richer predicate behind the HTTP {@code QUERY} endpoint.
     *
     * Written alongside {@link #matching(ProductFilter)} rather than replacing
     * it. The two answer different questions — that one backs a URL-driven
     * browse and is bound by what fits in a query string, this one backs a body
     * and is not — and folding them together would mean one signature carrying
     * the union of both, with half of it null on every call.
     *
     * @param tagCategoryIds category ids resolved from the requested tags, or
     *                       null when no tags were asked for. An <em>empty</em>
     *                       collection is not the same thing: it means tags were
     *                       requested and matched nothing, which must return no
     *                       products rather than all of them.
     * @param lowStockThreshold the boundary {@link StockStatus#LOW_STOCK} is
     *                          measured against
     */
    public static Specification<Product> matching(ProductQueryRequest request,
                                                  Collection<Long> tagCategoryIds,
                                                  int lowStockThreshold) {
        return (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();

            // Same reasoning as above: the category is on every response row, so
            // fetching it here keeps the page at one statement. Skipped for the
            // count query, which selects a Long and cannot carry a fetch join.
            if (Long.class != query.getResultType()) {
                root.fetch("category", JoinType.INNER);
            }

            if (request.hasKeyword()) {
                String pattern = "%" + request.keyword().toLowerCase().trim() + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("name")), pattern),
                        builder.like(builder.lower(root.get("sku")), pattern)));
            }

            if (request.categoryId() != null) {
                predicates.add(builder.equal(root.get("category").get("id"), request.categoryId()));
            }

            if (tagCategoryIds != null) {
                // Empty means "the tags matched no category", so nothing can
                // match. builder.disjunction() is a literal false - the alternative,
                // leaving the predicate off, would widen the search instead of
                // narrowing it and quietly return the whole catalogue.
                predicates.add(tagCategoryIds.isEmpty()
                        ? builder.disjunction()
                        : root.get("category").get("id").in(tagCategoryIds));
            }

            BigDecimal min = request.minPrice();
            BigDecimal max = request.maxPrice();
            if (min != null && max != null) {
                predicates.add(builder.between(root.get("price"), min, max));
            } else if (min != null) {
                predicates.add(builder.greaterThanOrEqualTo(root.get("price"), min));
            } else if (max != null) {
                predicates.add(builder.lessThanOrEqualTo(root.get("price"), max));
            }

            if (request.stockStatus() != null) {
                predicates.add(stockPredicate(request.stockStatus(), lowStockThreshold, root, query, builder));
            }

            return predicates.isEmpty() ? builder.conjunction() : builder.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * Stock as an {@code EXISTS} subquery rather than a join.
     *
     * A join would multiply rows if the one-to-one ever stopped being one, and
     * more importantly it cannot express {@code OUT_OF_STOCK} correctly: a
     * product with no inventory row at all is out of stock, and an inner join
     * drops it while a left join then needs a null check tangled into the same
     * predicate. {@code NOT EXISTS} covers both the zero-quantity row and the
     * missing row with one clause.
     */
    private static Predicate stockPredicate(StockStatus status, int lowStockThreshold,
                                            Root<Product> root,
                                            CriteriaQuery<?> query,
                                            CriteriaBuilder builder) {

        Subquery<Long> stocked = query.subquery(Long.class);
        Root<Inventory> inventory = stocked.from(Inventory.class);

        Predicate sameProduct = builder.equal(inventory.get("product").get("id"), root.get("id"));
        Predicate hasUnits = builder.greaterThan(inventory.get("quantity"), 0);

        stocked.select(inventory.get("id"));

        return switch (status) {
            case IN_STOCK -> {
                stocked.where(builder.and(sameProduct, hasUnits));
                yield builder.exists(stocked);
            }
            case LOW_STOCK -> {
                stocked.where(builder.and(sameProduct, hasUnits,
                        builder.lessThanOrEqualTo(inventory.get("quantity"), lowStockThreshold)));
                yield builder.exists(stocked);
            }
            case OUT_OF_STOCK -> {
                stocked.where(builder.and(sameProduct, hasUnits));
                yield builder.not(builder.exists(stocked));
            }
        };
    }
}
