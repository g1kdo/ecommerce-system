package rw.smart.ecommerce.core.product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import rw.smart.ecommerce.core.category.dao.CategoryRepository;
import rw.smart.ecommerce.core.category.model.Category;
import rw.smart.ecommerce.core.inventory.dao.InventoryRepository;
import rw.smart.ecommerce.core.inventory.model.Inventory;
import rw.smart.ecommerce.core.product.dao.ProductRepository;
import rw.smart.ecommerce.core.product.model.Product;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The HTTP {@code QUERY} endpoint, exercised as an actual request.
 *
 * This is the test that matters for this feature. The mapping is assembled from
 * three separate pieces — a composed annotation, a custom {@code RequestCondition}
 * and a {@code WebMvcRegistrations} hook — and any one of them being wrong
 * produces a 404 rather than a startup failure. Nothing short of dispatching a
 * real {@code QUERY} request proves they are connected.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
// Fixtures roll back with the test rather than being deleted by hand. MockMvc
// dispatches on this thread, so the handler joins this transaction and sees
// them; cleaning up manually would need its own transaction for the inventory
// delete and would leave rows behind whenever an assertion failed first.
@Transactional
@DisplayName("Catalogue search over the HTTP QUERY method")
class ProductQueryMethodTest {

    private static final String PATH = "/api/v1/products/search";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

    private final List<Long> createdProducts = new ArrayList<>();
    private Category category;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);

        category = new Category();
        category.setName("QueryFixture " + tag);
        category.setDescription("Fixture for the QUERY endpoint test");
        category = categoryRepository.save(category);

        persistProduct("Cheap Widget " + tag, new BigDecimal("10.00"), 50);
        persistProduct("Costly Widget " + tag, new BigDecimal("900.00"), 3);
        persistProduct("Absent Widget " + tag, new BigDecimal("40.00"), 0);
    }

    /**
     * The whole point of the feature: a body on a safe, idempotent method.
     *
     * If {@code HttpQueryWebMvcConfig} were not registered, or the condition
     * never matched, this would be a 404.
     */
    @Test
    @DisplayName("a QUERY request carrying a JSON filter reaches the handler")
    void queryMethodIsRoutedToTheHandler() throws Exception {
        mockMvc.perform(query(PATH).content("""
                        {"keyword": "Widget %s", "sort": {"field": "price", "direction": "ASC"}}
                        """.formatted(tag)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(3))
                // Sorting travels in the body like everything else; ascending by
                // price puts the cheap one first.
                .andExpect(jsonPath("$.data.content[0].price").value(10.00));
    }

    @Test
    @DisplayName("an empty body means the whole catalogue, not an error")
    void emptyFilterIsValid() throws Exception {
        mockMvc.perform(query(PATH).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").isNumber());
    }

    @Test
    @DisplayName("price bounds and stock status narrow the result together")
    void multipleCriteriaCombine() throws Exception {
        mockMvc.perform(query(PATH).content("""
                        {"keyword": "Widget %s", "maxPrice": 100.00, "stockStatus": "IN_STOCK"}
                        """.formatted(tag)))
                .andExpect(status().isOk())
                // Cheap is under 100 and stocked. Costly is stocked but over the
                // bound; Absent is under it but has no units.
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("Cheap Widget " + tag));
    }

    /**
     * A product with a zero-quantity inventory row and a product with no row at
     * all are both out of stock. The specification uses {@code NOT EXISTS}
     * precisely so the two cases need not be distinguished.
     */
    @Test
    @DisplayName("OUT_OF_STOCK finds the zero-quantity product")
    void outOfStockMatchesZeroQuantity() throws Exception {
        mockMvc.perform(query(PATH).content("""
                        {"keyword": "Widget %s", "stockStatus": "OUT_OF_STOCK"}
                        """.formatted(tag)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("Absent Widget " + tag));
    }

    @Test
    @DisplayName("a tag that matches no category returns nothing, not everything")
    void unmatchedTagReturnsEmpty() throws Exception {
        // The failure mode worth guarding: dropping the predicate when the tag
        // resolves to no categories would widen the search to the whole
        // catalogue rather than narrowing it to nothing.
        mockMvc.perform(query(PATH).content("""
                        {"categoryTags": ["no-such-tag-%s"]}
                        """.formatted(tag)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    @DisplayName("the endpoint is public, like the rest of the catalogue")
    void searchNeedsNoCredentials() throws Exception {
        // The chain's catalogue rule is GET-only, so this passes only because
        // SecurityConfig carries an explicit QUERY matcher for this path.
        mockMvc.perform(query(PATH).content("{}"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a GET to the same path is 405 with an Allow header, not 404")
    void wrongVerbIsMethodNotAllowed() throws Exception {
        // A verb mismatch in a custom condition would otherwise surface as 404,
        // which would tell a client the resource does not exist when it does.
        mockMvc.perform(MockMvcRequestBuilders.get(PATH))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "QUERY"));
    }

    @Test
    @DisplayName("validation still applies to a body arriving on a custom verb")
    void invalidBodyIsRejected() throws Exception {
        mockMvc.perform(query(PATH).content("""
                        {"minPrice": -5.00}
                        """))
                .andExpect(status().isBadRequest());
    }

    /**
     * MockMvc has no {@code query()} builder, for the same reason Spring has no
     * {@code RequestMethod.QUERY} — so the verb is named as a string, which is
     * all {@code request(String, ...)} ever needed.
     */
    private MockHttpServletRequestBuilder query(String path) {
        return MockMvcRequestBuilders.request("QUERY", java.net.URI.create(path))
                .contentType(MediaType.APPLICATION_JSON);
    }

    private void persistProduct(String name, BigDecimal price, int quantity) {
        Product product = new Product();
        product.setName(name);
        product.setPrice(price);
        product.setSku("QRY-" + UUID.randomUUID().toString().substring(0, 12));
        product.setCategory(category);

        Product saved = productRepository.save(product);
        createdProducts.add(saved.getId());

        Inventory inventory = new Inventory();
        inventory.setProduct(saved);
        inventory.setQuantity(quantity);
        inventoryRepository.save(inventory);
    }
}
