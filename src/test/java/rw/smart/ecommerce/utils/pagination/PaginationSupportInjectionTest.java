package rw.smart.ecommerce.utils.pagination;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Guards the one thing the Lombok refactor could break silently.
 *
 * {@code @RequiredArgsConstructor} generates a constructor, and by default Lombok
 * does <em>not</em> carry a field's {@code @Value} onto the generated parameter.
 * If that annotation is lost, Spring has an {@code int} parameter it cannot
 * resolve — or, worse, a class that starts with zeros in its size fields. A page
 * size of zero is not a compile error and not a startup error; it is a
 * {@code PageRequest.of(0, 0)} at the first request that omits {@code size}.
 *
 * {@code lombok.config} fixes that with {@code lombok.copyableAnnotations}. This
 * test is what proves the config file is actually being read, because nothing
 * else in the suite exercises the defaults rather than passing sizes explicitly.
 *
 * <h4>Requires PostgreSQL</h4>
 *
 * <pre>createdb -U postgres smart_ecommerce_test_db</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Pagination defaults survive constructor generation")
class PaginationSupportInjectionTest {

    @Autowired
    private PaginationSupport pagination;

    @Test
    @DisplayName("an omitted size falls back to app.pagination.default-page-size, not zero")
    void defaultPageSizeIsInjected() {
        Pageable pageable = pagination.forProducts(null, null, null, null);

        assertEquals(20, pageable.getPageSize(),
                "the default came out wrong, which means @Value did not reach the generated constructor");
        assertEquals(0, pageable.getPageNumber());
    }

    @Test
    @DisplayName("an oversized page is capped at app.pagination.max-page-size")
    void maxPageSizeIsInjected() {
        assertEquals(100, pagination.forProducts(0, 5_000, null, null).getPageSize(),
                "the cap came out wrong, so the second @Value did not reach the constructor either");
    }

    @Test
    @DisplayName("the report helpers inherit the same bounds")
    void reportHelpersUseTheSameBounds() {
        assertEquals(20, pagination.forReport(null, null).getPageSize());
        assertEquals(100, pagination.limit(5_000).getPageSize());
        assertEquals(10, pagination.limit(null).getPageSize());
    }
}
