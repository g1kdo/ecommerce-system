package rw.smart.ecommerce.core.product.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.config.http.HttpQuery;
import rw.smart.ecommerce.config.http.HttpQueryRequestCondition;
import rw.smart.ecommerce.core.product.dto.ProductQueryRequest;
import rw.smart.ecommerce.core.product.dto.ProductResponse;
import rw.smart.ecommerce.core.product.service.ProductService;
import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.io.IOException;

/**
 * Catalogue search over the HTTP {@code QUERY} method.
 *
 * <h2>Why not {@code GET}, and why not {@code POST}</h2>
 *
 * This search carries a keyword, a category, an open-ended tag list, two price
 * bounds, a stock predicate and a sort spec.
 *
 * {@code GET} is semantically right and structurally wrong. That filter has no
 * bounded size, and a query string does: servers and proxies impose their own
 * URL limits, and exceeding one produces a 414 at best and a silent truncation —
 * a search that quietly returns the wrong results — at worst.
 *
 * {@code POST} is structurally right and semantically wrong. It announces to
 * every intermediary that the request may change state. That forfeits caching,
 * makes a retry after a timeout unsafe rather than free, and tells the next
 * person reading the code that searching the catalogue writes something.
 *
 * {@code QUERY} is both: a request body, with the safe and idempotent guarantees
 * {@code GET} carries. Nothing here mutates, and running it twice is
 * indistinguishable from running it once.
 *
 * <h2>The honest caveat</h2>
 *
 * {@code QUERY} is an IETF draft, not a published RFC. Intermediaries are not
 * obliged to know it, and some will refuse an unrecognised method outright — so
 * this is a sound choice behind a known ingress and a risky one at an untested
 * public edge. The plain {@code GET /api/v1/products} browse endpoint remains,
 * and covers the simple case for any client that cannot send this.
 *
 * @see rw.smart.ecommerce.config.http.HttpQuery for how the verb is mapped
 */
@RestController
@Tag(name = "Catalogue search (HTTP QUERY)",
        description = "Multi-criteria product search carrying its filter in the request body")
@RequiredArgsConstructor
public class ProductQueryController {

    static final String PATH = "/api/v1/products/search";

    private final ProductService productService;

    /**
     * Public, like the rest of the catalogue. Browsing a shop does not require an
     * account, and this endpoint discloses nothing that
     * {@code GET /api/v1/products} does not.
     */
    @Operation(summary = "Search the catalogue (HTTP QUERY)",
            description = """
                    Send the filter as a JSON body with the `QUERY` method. Every field is
                    optional; `{}` returns the whole catalogue.

                    ```
                    QUERY /api/v1/products/search
                    Content-Type: application/json

                    {
                      "keyword": "headphones",
                      "categoryTags": ["audio", "clearance"],
                      "minPrice": 20.00,
                      "maxPrice": 250.00,
                      "stockStatus": "IN_STOCK",
                      "sort": { "field": "price", "direction": "ASC" },
                      "page": 0,
                      "size": 20
                    }
                    ```

                    `categoryTags` matches products whose category carries **any** of the
                    tags - they overlap by design, which is what separates a tag from a
                    parent category.""")
    @HttpQuery(value = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<StandardResponse<PageResponse<ProductResponse>>> search(
            @Valid @RequestBody ProductQueryRequest request) {

        PageResponse<ProductResponse> results = productService.query(request);
        return ResponseEntity.ok(StandardResponse.ok(
                results.totalElements() + " product(s) matched", results));
    }

    /**
     * Answers a wrong verb with 405 and an {@code Allow} header.
     *
     * Without this the path would 404 for a {@code GET}, because the verb
     * mismatch happens in a custom condition and Spring only derives 405 from a
     * mismatch on the built-in method condition. A 404 would be actively
     * misleading: the resource exists, and telling a client it does not is how
     * someone spends an afternoon checking their URL.
     *
     * This mapping and the {@code QUERY} one share a path without ambiguity
     * because {@code RequestConditionHolder} ranks the mapping that carries a
     * custom condition above the one that does not.
     */
    @Operation(hidden = true)
    @RequestMapping(path = PATH,
            method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT,
                    RequestMethod.PATCH, RequestMethod.DELETE})
    public ResponseEntity<StandardResponse<Void>> methodNotAllowed(HttpServletRequest request,
                                                                   HttpServletResponse response)
            throws IOException {

        response.setHeader(HttpHeaders.ALLOW, HttpQueryRequestCondition.METHOD);

        if (wantsHtml(request)) {
            // Somebody typed the URL into a browser. Returning a JSON envelope it
            // never asked for is a 406 with no body at all — less useful than the
            // 404 this method exists to avoid. sendError re-dispatches to the
            // error page, which explains a 405 in words.
            response.sendError(HttpStatus.METHOD_NOT_ALLOWED.value());
            return null;
        }

        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(StandardResponse.error(HttpStatus.METHOD_NOT_ALLOWED,
                        "This endpoint is reached with the HTTP QUERY method. "
                                + "Use GET /api/v1/products for the simple browse."));
    }

    /** A top-level browser navigation asks for HTML; an API client does not. */
    private boolean wantsHtml(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        return accept != null && accept.contains(MediaType.TEXT_HTML_VALUE);
    }
}
