package rw.smart.ecommerce.core.product.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Caching;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.config.CacheConfig;
import rw.smart.ecommerce.utils.pagination.PaginationSupport;
import rw.smart.ecommerce.core.category.model.Category;
import rw.smart.ecommerce.core.inventory.model.Inventory;
import rw.smart.ecommerce.core.product.model.Product;
import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.core.category.dto.CategoryResponse;
import rw.smart.ecommerce.core.category.service.CategoryTagService;
import rw.smart.ecommerce.core.product.dto.ProductFilter;
import rw.smart.ecommerce.core.product.dto.ProductQueryRequest;
import rw.smart.ecommerce.core.product.dao.projection.LowStockProduct;
import rw.smart.ecommerce.core.product.dto.LowStockResponse;
import rw.smart.ecommerce.core.product.dto.ProductRequest;
import rw.smart.ecommerce.core.report.dto.ReportDtos.RelatedProductResponse;
import rw.smart.ecommerce.core.product.dto.ProductResponse;
import rw.smart.ecommerce.core.category.dao.CategoryRepository;
import rw.smart.ecommerce.core.inventory.dao.InventoryRepository;
import rw.smart.ecommerce.core.order.dao.OrderItemRepository;
import rw.smart.ecommerce.core.product.dao.ProductRepository;
import rw.smart.ecommerce.core.review.dao.ReviewRepository;
import rw.smart.ecommerce.core.product.dao.spec.ProductSpecifications;
import rw.smart.ecommerce.core.product.service.ProductService;
import rw.smart.ecommerce.core.product.service.SkuGenerator;
import rw.smart.ecommerce.utils.exceptions.DuplicateResourceException;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProductServiceImpl implements ProductService {

    /**
     * Anything at or below this many units is treated as needing a reorder.
     *
     * Shared by the reorder report and by StockStatus.LOW_STOCK in the catalogue
     * query, so a product cannot be "low" in one view and not the other.
     */
    private static final int DEFAULT_LOW_STOCK_THRESHOLD = 5;

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final InventoryRepository inventoryRepository;
    private final OrderItemRepository orderItemRepository;
    private final ReviewRepository reviewRepository;
    private final PaginationSupport pagination;
    private final CategoryTagService categoryTagService;

    @Override
    // A new product changes the catalogue-shaped reports (category summary,
    // stock distribution). It has no cache entry of its own to evict yet.
    @CacheEvict(value = CacheConfig.CATALOGUE_REPORTS, allEntries = true)
    @Transactional
    public ProductResponse create(ProductRequest request) {
        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> ResourceNotFoundException.of("Category", request.categoryId()));

        Product product = new Product();
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(category);

        // The SKU embeds the product id, and the id only exists after the insert -
        // so the row is written once to obtain it, then stamped with the real SKU.
        // Deriving the SKU from the primary key is what makes it unique without a
        // lookup, a counter table, or a retry on collision.
        //
        // The placeholder exists only to satisfy the NOT NULL and UNIQUE
        // constraints for the width of this transaction. Relaxing the column to
        // nullable would be the easier change and the wrong one: it would leave
        // the database unable to reject a product with no SKU at all.
        product.setSku(temporarySku());
        Product saved = productRepository.save(product);

        saved.setSku(SkuGenerator.generate(category, saved.getId(), LocalDate.now()));
        saved = productRepository.save(saved);

        // Every product gets an inventory row up front so stock lookups never have
        // to special-case a missing row later.
        int initialStock = request.initialStock() == null ? 0 : request.initialStock();
        Inventory inventory = new Inventory();
        inventory.setProduct(saved);
        inventory.setQuantity(initialStock);
        inventoryRepository.save(inventory);

        return ProductResponse.from(saved, initialStock);
    }

    @Override
    // @CachePut rather than @CacheEvict: this method returns exactly what
    // findById would return next, so replacing the entry beats dropping it and
    // making the next reader pay for the reload. Safe only because the cache
    // manager is transaction aware - the put is deferred until commit, so a
    // constraint violation at flush cannot leave an uncommitted price cached.
    @Caching(
            put = @CachePut(value = CacheConfig.PRODUCTS, key = "#id"),
            evict = @CacheEvict(value = CacheConfig.CATALOGUE_REPORTS, allEntries = true))
    @Transactional
    public ProductResponse update(Long id, ProductRequest request) {
        Product product = productRepository.findWithCategoryById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("Product", id));

        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> ResourceNotFoundException.of("Category", request.categoryId()));

        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(category);
        // The SKU is deliberately not touched. It is printed on labels and
        // recorded against past order lines; changing it because the product moved
        // category would invalidate both.

        Product saved = productRepository.save(product);
        // initialStock is intentionally ignored on update — stock is adjusted
        // through the inventory endpoint so the two paths cannot disagree.
        return ProductResponse.from(saved, currentStock(id));
    }

    @Override
    @Cacheable(value = CacheConfig.PRODUCTS, key = "#id")
    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        Product product = productRepository.findWithCategoryById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("Product", id));

        return ProductResponse.from(product, currentStock(id));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> browse(ProductFilter filter, Integer page, Integer size,
                                                String sortBy, String direction) {

        ProductFilter effective = filter == null ? ProductFilter.empty() : filter;
        Pageable pageable = pagination.forProducts(page, size, sortBy, direction);

        Page<Product> products = productRepository.findAll(ProductSpecifications.matching(effective), pageable);

        // Stock for the whole page in one query rather than one per row.
        Map<Long, Integer> stockByProduct = stockFor(products.getContent());

        return PageResponse.from(products,
                product -> ProductResponse.from(product, stockByProduct.getOrDefault(product.getId(), 0)));
    }

    /**
     * The HTTP {@code QUERY} catalogue search.
     *
     * Deliberately not cached. {@code findById} is cached because one product is
     * asked for repeatedly by the same key; a multi-criteria query has a key
     * space the size of every combination of six optional filters, so a cache
     * over it would evict itself before it ever served a hit and would only add
     * memory pressure.
     */
    @Override
    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> query(ProductQueryRequest request) {
        ProductQueryRequest effective = request == null ? ProductQueryRequest.empty() : request;

        // Resolved before the SQL runs, because the tags live in the document
        // store and cannot be joined to. Null when no tags were asked for; an
        // empty set when they were asked for and matched nothing, which the
        // specification treats as "no products" rather than "no filter".
        Collection<Long> tagCategoryIds = effective.hasTags()
                ? categoryIdsCarryingAnyTag(effective.categoryTags())
                : null;

        Pageable pageable = pagination.forProducts(
                effective.page(), effective.size(), effective.sortField(), effective.sortDirection());

        Page<Product> products = productRepository.findAll(
                ProductSpecifications.matching(effective, tagCategoryIds, DEFAULT_LOW_STOCK_THRESHOLD), pageable);

        Map<Long, Integer> stockByProduct = stockFor(products.getContent());

        return PageResponse.from(products,
                product -> ProductResponse.from(product, stockByProduct.getOrDefault(product.getId(), 0)));
    }

    /**
     * Categories carrying any of the requested tags.
     *
     * The union, not the intersection: tags overlap by design — that is what
     * distinguishes them from a parent column — so asking for "seasonal" and
     * "clearance" means either, the way a faceted filter behaves everywhere else.
     *
     * Tag reads degrade to empty when the document store is unreachable rather
     * than failing, which is the contract {@code CategoryTagService} already
     * states. The consequence here is honest and worth knowing: a tag filter
     * silently matches nothing while Mongo is down, rather than silently matching
     * everything.
     */
    private Collection<Long> categoryIdsCarryingAnyTag(List<String> tags) {
        return tags.stream()
                .filter(tag -> tag != null && !tag.isBlank())
                .flatMap(tag -> categoryTagService.findCategoriesByTag(tag).stream())
                .map(CategoryResponse::id)
                .collect(Collectors.toSet());
    }

    @Override
    @Caching(evict = {
            @CacheEvict(value = CacheConfig.PRODUCTS, key = "#id"),
            @CacheEvict(value = CacheConfig.CATALOGUE_REPORTS, allEntries = true)})
    @Transactional
    public void delete(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("Product", id));

        // Order items snapshot the price but still reference the product row, and
        // the FK is RESTRICT — deleting would erase a customer's order history.
        if (orderItemRepository.existsByProductId(id))
            throw new DuplicateResourceException(
                    "Cannot delete product " + id + " because it appears in existing orders.");

        inventoryRepository.deleteByProductId(id);
        productRepository.delete(product);

        // Documents have no cascading foreign key, so the reviews are cleaned up
        // explicitly. A document-store failure here must not roll back the
        // relational delete that already succeeded.
        try {
            long removed = reviewRepository.deleteByProductId(id);
            log.debug("Removed {} review document(s) for deleted product {}", removed, id);
        } catch (RuntimeException e) {
            log.warn("Product {} was deleted but its review documents could not be removed: {}", id, e.getMessage());
        }
    }

    /**
     * The {@code Pageable} is deliberately unsorted: the ranking (lowest stock
     * first) is in the query, and letting a caller re-sort would not reorder the
     * page, it would change which products appear on it.
     */
    @Override
    @Transactional(readOnly = true)
    public PageResponse<LowStockResponse> findLowStock(Integer threshold, Integer page, Integer size) {
        int effective = threshold == null || threshold < 0 ? DEFAULT_LOW_STOCK_THRESHOLD : threshold;

        Page<LowStockProduct> rows = productRepository.findLowStock(effective, pagination.forReport(page, size));
        return PageResponse.from(rows, LowStockResponse::from);
    }

    /**
     * Cached in {@code SALES_REPORTS} rather than a catalogue cache, which looks
     * odd on a product endpoint until you look at what the query reads: it groups
     * over order_items, not over products. A catalogue edit cannot change the
     * answer, and a new order can — so this belongs with the caches that expire
     * on a clock rather than the ones an administrator's writes evict.
     */
    @Override
    @Cacheable(value = CacheConfig.SALES_REPORTS, key = "'related:' + #id + ':' + #limit")
    @Transactional(readOnly = true)
    public List<RelatedProductResponse> findRelated(Long id, Integer limit) {
        if (!productRepository.existsById(id))
            throw ResourceNotFoundException.of("Product", id);

        return orderItemRepository.findBoughtTogetherWith(id, (int) pagination.limit(limit).getPageSize()).stream()
                .map(RelatedProductResponse::from)
                .toList();
    }

    /**
     * Never reaches a client and never survives the transaction that created it.
     * A random suffix rather than a fixed string, so two concurrent creates cannot
     * collide on the unique index before either has its real SKU.
     */
    private String temporarySku() {
        return "TMP-" + UUID.randomUUID();
    }

    private int currentStock(Long productId) {
        return productRepository.findStockQuantity(productId).orElse(0);
    }

    /**
     * Stock for a whole page of products, keyed by product id. Hibernate resolves
     * {@code getProduct().getId()} from the foreign key without initializing the
     * lazy proxy, so this stays a single query.
     */
    private Map<Long, Integer> stockFor(List<Product> products) {
        if (products.isEmpty()) return Map.of();

        List<Long> ids = products.stream().map(Product::getId).toList();
        return inventoryRepository.findByProductIdIn(ids).stream()
                .collect(Collectors.toMap(
                        inventory -> inventory.getProduct().getId(),
                        Inventory::getQuantity,
                        (first, second) -> first));
    }
}
