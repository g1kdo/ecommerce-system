package rw.smart.ecommerce.security.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The limiter, exercised without a Spring context.
 *
 * Deliberately not a {@code @SpringBootTest}: the filter is registered ahead of
 * the security chain and takes three collaborators, so driving it with
 * {@code MockHttpServletRequest} tests the thing itself rather than the wiring —
 * and does so in milliseconds, which matters for the concurrency case below
 * where the assertion covers sixteen hundred consumptions.
 *
 * The test profile sets {@code app.ratelimit.enabled=false} so the rest of the
 * suite is not throttled by its own volume, which a context-based test here
 * would have to undo anyway.
 */
@DisplayName("Bucket4j rate limiting")
class RateLimitFilterTest {

    private RateLimitProperties properties;
    private RateLimitRegistry registry;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        properties = new RateLimitProperties();
        properties.setEnabled(true);
        registry = new RateLimitRegistry(properties);
        filter = new RateLimitFilter(registry, properties, new ObjectMapper());
    }

    private MockHttpServletResponse call(String method, String path, String clientIp) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(clientIp);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    @DisplayName("refuses the sixth login attempt in a minute with 429 and a Retry-After")
    void refusesTheSixthLoginAttempt() throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(200, call("POST", "/api/v1/auth/login", "10.0.0.1").getStatus(),
                    "attempt " + attempt + " should be inside the capacity of 5");
        }

        MockHttpServletResponse refused = call("POST", "/api/v1/auth/login", "10.0.0.1");

        assertEquals(429, refused.getStatus());
        assertTrue(refused.getContentAsString().contains("Rate limit exceeded"));

        // Floored at one: Retry-After: 0 is an invitation to spin.
        long retryAfter = Long.parseLong(refused.getHeader("Retry-After"));
        assertTrue(retryAfter >= 1 && retryAfter <= 60,
                "Retry-After should fall inside the refill period, was " + retryAfter);
        assertEquals("0", refused.getHeader("X-RateLimit-Remaining"));
    }

    @Test
    @DisplayName("buckets are per client, so one address cannot exhaust another")
    void bucketsArePerClient() throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            call("POST", "/api/v1/auth/login", "10.0.0.1");
        }
        assertEquals(429, call("POST", "/api/v1/auth/login", "10.0.0.1").getStatus());

        assertEquals(200, call("POST", "/api/v1/auth/login", "10.0.0.2").getStatus(),
                "a second address must start with a full bucket");
    }

    @Test
    @DisplayName("buckets are per tier, so browsing does not spend the login allowance")
    void bucketsArePerTier() throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            call("POST", "/api/v1/auth/login", "10.0.0.3");
        }
        assertEquals(429, call("POST", "/api/v1/auth/login", "10.0.0.3").getStatus());

        assertEquals(200, call("GET", "/api/v1/products/1", "10.0.0.3").getStatus(),
                "the public-read tier has its own bucket");
    }

    @Test
    @DisplayName("a write to a catalogue path is a mutation, not a public read")
    void writesToCataloguePathsAreMutations() throws Exception {
        MockHttpServletResponse response = call("POST", "/api/v1/products", "10.0.0.4");

        assertEquals(200, response.getStatus());
        // The mutation tier's capacity, not the public-read tier's 100.
        assertEquals("60", response.getHeader("X-RateLimit-Limit"));
    }

    @Test
    @DisplayName("health probes are never limited, whatever the volume")
    void healthProbesAreExempt() throws Exception {
        // The load-bearing case: limiting a liveness probe gets the pod
        // restarted under exactly the load the limiter was protecting it from.
        for (int probe = 0; probe < 500; probe++) {
            assertEquals(200, call("GET", "/actuator/health/liveness", "10.0.0.5").getStatus());
        }
    }

    @Test
    @DisplayName("X-Forwarded-For is ignored unless it is explicitly trusted")
    void forwardedForIsIgnoredByDefault() throws Exception {
        // One source address throughout, a different forged XFF on each call.
        // Were the header trusted, this would be six fresh buckets.
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(200, callWithForwardedFor("10.0.0.6", "203.0.113." + attempt).getStatus());
        }

        assertEquals(429, callWithForwardedFor("10.0.0.6", "203.0.113.99").getStatus(),
                "a forged X-Forwarded-For must not mint a fresh bucket");
    }

    @Test
    @DisplayName("X-Forwarded-For does key the bucket once it is trusted")
    void forwardedForIsHonouredWhenTrusted() throws Exception {
        properties.setTrustForwardedFor(true);

        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(200, callWithForwardedFor("10.0.0.8", "203.0.113.10").getStatus());
        }
        assertEquals(429, callWithForwardedFor("10.0.0.8", "203.0.113.10").getStatus());

        // The first entry, not the last: proxies append, so the head of the list
        // is the caller and the tail is the nearest hop.
        assertEquals(200, callWithForwardedFor("10.0.0.8", "203.0.113.11, 10.0.0.8").getStatus());
    }

    private MockHttpServletResponse callWithForwardedFor(String remoteAddr, String forwardedFor) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr(remoteAddr);
        request.addHeader("X-Forwarded-For", forwardedFor);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    @DisplayName("the registry hands out exactly the configured tokens under concurrency")
    void consumptionIsExactUnderConcurrency() throws Exception {
        // The property this asserts is the one a non-atomic get-then-put would
        // break: two threads racing on a client first request each build a
        // bucket, one overwrites the other, and the client quietly receives more
        // than its allowance.
        long capacity = properties.limitFor(RateLimitTier.MUTATION).getCapacity();

        int threads = 16;
        int callsPerThread = 100;
        AtomicInteger permitted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < callsPerThread; i++) {
                            if (registry.tryConsume(RateLimitTier.MUTATION, "10.0.0.7").isConsumed()) {
                                permitted.incrementAndGet();
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "workers should finish promptly");
        } finally {
            pool.shutdownNow();
        }

        // Greedy refill drips tokens while the run is in progress, so the count
        // can exceed the capacity by however many refill increments elapsed -
        // milliseconds against a one-minute period, so at most one or two. It
        // must never be materially above capacity, and never below it.
        assertTrue(permitted.get() >= capacity,
                "every token in the bucket should have been spendable, got " + permitted.get());
        assertTrue(permitted.get() <= capacity + 2,
                "no more than capacity plus in-flight refill should be granted, got " + permitted.get());

        RateLimitStats stats = registry.stats();
        assertEquals((long) threads * callsPerThread,
                stats.permittedByTier().get("MUTATION") + stats.rejectedByTier().get("MUTATION"),
                "every attempt should be counted exactly once");
    }

    @Test
    @DisplayName("the registry fails closed once it is at its client ceiling")
    void failsClosedAtTheCeiling() {
        properties.setMaxTrackedClients(3);

        for (int client = 0; client < 3; client++) {
            assertTrue(registry.tryConsume(RateLimitTier.MUTATION, "10.1.0." + client).isConsumed());
        }

        assertFalse(registry.tryConsume(RateLimitTier.MUTATION, "10.1.0.99").isConsumed(),
                "a limiter that switches itself off at its ceiling is not a limiter");
        assertEquals(1, registry.stats().refusedForCapacity());
    }

    @Test
    @DisplayName("idle buckets are swept and a bucket in use is not")
    void sweepDropsOnlyIdleBuckets() {
        registry.tryConsume(RateLimitTier.MUTATION, "10.2.0.1");
        assertEquals(1, registry.stats().trackedClients());

        // A TTL of zero makes every bucket idle by the time the sweep reads it.
        properties.setIdleBucketTtl(Duration.ZERO);
        registry.sweepIdleBuckets();
        assertEquals(0, registry.stats().trackedClients());

        properties.setIdleBucketTtl(Duration.ofMinutes(10));
        registry.tryConsume(RateLimitTier.MUTATION, "10.2.0.2");
        registry.sweepIdleBuckets();
        assertEquals(1, registry.stats().trackedClients(), "a bucket just used must survive the sweep");
    }

    @Test
    @DisplayName("the whole filter is inert when the limiter is switched off")
    void disabledLimiterLetsEverythingThrough() throws Exception {
        properties.setEnabled(false);

        for (int attempt = 0; attempt < 50; attempt++) {
            assertEquals(200, call("POST", "/api/v1/auth/login", "10.3.0.1").getStatus());
        }
        assertEquals(0, registry.stats().trackedClients(), "no bucket should have been created at all");
    }
}
