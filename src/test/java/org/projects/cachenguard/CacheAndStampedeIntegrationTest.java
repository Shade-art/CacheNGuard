package org.projects.cachenguard;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.ProductService;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.jpa.properties.hibernate.generate_statistics=true"
)
@Import(CacheAndStampedeIntegrationTest.RepoHookConfig.class)
class CacheAndStampedeIntegrationTest {

    @TestConfiguration
    static class RepoHookConfig {
        static final AtomicInteger findByIdCallCount = new AtomicInteger(0);
        static volatile Consumer<Long> onFindById = null;
        static volatile Runnable onSave = null;

        @Bean
        static BeanPostProcessor productRepositoryHookPostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof ProductRepository target) {
                        return Proxy.newProxyInstance(
                                ProductRepository.class.getClassLoader(),
                                new Class<?>[]{ProductRepository.class},
                                (proxy, method, args) -> {
                                    if ("findById".equals(method.getName()) && args != null && args.length == 1) {
                                        findByIdCallCount.incrementAndGet();
                                        Consumer<Long> hook = onFindById;
                                        if (hook != null) {
                                            hook.accept((Long) args[0]);
                                        }
                                    } else if ("save".equals(method.getName())) {
                                        Runnable hook = onSave;
                                        if (hook != null) {
                                            hook.run();
                                        }
                                    }
                                    try {
                                        return method.invoke(target, args);
                                    } catch (InvocationTargetException e) {
                                        throw e.getTargetException();
                                    }
                                }
                        );
                    }
                    return bean;
                }
            };
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductCacheService productCacheService;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final List<Long> createdProductIds = new ArrayList<>();

    private Statistics hibernateStats() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private Product createTestProductInDb(String name, long price, long stock) {
        Product p = new Product();
        p.setName(name);
        p.setPrice(price);
        p.setStock(stock);
        Product saved = productRepository.save(p);
        createdProductIds.add(saved.getId());
        return saved;
    }

    private void clearRedisForProduct(Long id) {
        redisTemplate.delete(List.of(
                "product:" + id,
                "lock:product:" + id,
                "lock:product" + id
        ));
    }

    @BeforeEach
    void resetHooks() {
        RepoHookConfig.onFindById = null;
        RepoHookConfig.onSave = null;
        RepoHookConfig.findByIdCallCount.set(0);
    }

    @AfterEach
    void cleanup() {
        RepoHookConfig.onFindById = null;
        RepoHookConfig.onSave = null;
        for (Long id : createdProductIds) {
            clearRedisForProduct(id);
            if (productRepository.existsById(id)) {
                productRepository.deleteById(id);
            }
        }
        createdProductIds.clear();
        clearRedisForProduct(999999L);
    }

    private HttpResponse<String> httpGet(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> httpPut(String path, ProductDetailsDto dto) throws Exception {
        String body = objectMapper.writeValueAsString(dto);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> httpDelete(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .DELETE()
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("Task 2: Cache-aside queries PostgreSQL on miss, caches in Redis, skips PostgreSQL on hit")
    void testCacheAside_missThenHit() throws Exception {
        Product p = createTestProductInDb("CacheAside Phone", 799L, 25L);
        Long id = p.getId();
        clearRedisForProduct(id);

        RepoHookConfig.findByIdCallCount.set(0);
        hibernateStats().clear();

        // First GET (cache miss)
        HttpResponse<String> res1 = httpGet("/api/products/" + id);
        assertEquals(200, res1.statusCode());
        Product fetched1 = objectMapper.readValue(res1.body(), Product.class);
        assertEquals("CacheAside Phone", fetched1.getName());

        long dbLoadsAfterMiss = hibernateStats().getEntityLoadCount();
        int repoCallsAfterMiss = RepoHookConfig.findByIdCallCount.get();

        assertEquals(1, repoCallsAfterMiss, "PostgreSQL findById should be called once on miss");
        assertEquals(1, dbLoadsAfterMiss, "Hibernate should load entity once from PostgreSQL on miss");
        assertNotNull(redisTemplate.opsForValue().get("product:" + id),
                "Redis should contain product:" + id + " after miss");

        // Second GET (cache hit)
        RepoHookConfig.findByIdCallCount.set(0);
        hibernateStats().clear();

        HttpResponse<String> res2 = httpGet("/api/products/" + id);
        assertEquals(200, res2.statusCode());
        Product fetched2 = objectMapper.readValue(res2.body(), Product.class);
        assertEquals("CacheAside Phone", fetched2.getName());

        long dbLoadsAfterHit = hibernateStats().getEntityLoadCount();
        int repoCallsAfterHit = RepoHookConfig.findByIdCallCount.get();

        assertEquals(0, repoCallsAfterHit, "PostgreSQL findById must NOT be called on cache hit");
        assertEquals(0, dbLoadsAfterHit, "Hibernate must NOT query PostgreSQL on cache hit");
    }

    @Test
    @DisplayName("Task 2b: Cache TTL in Redis should be 10 minutes (600 seconds)")
    void testCacheAside_ttlIsTenMinutes() throws Exception {
        Product p = createTestProductInDb("TTL Check Item", 199L, 5L);
        Long id = p.getId();
        clearRedisForProduct(id);

        HttpResponse<String> res = httpGet("/api/products/" + id);
        assertEquals(200, res.statusCode());

        Long ttlSeconds = redisTemplate.getExpire("product:" + id, TimeUnit.SECONDS);
        assertNotNull(ttlSeconds);
        assertTrue(ttlSeconds > 550 && ttlSeconds <= 600,
                "Expected ~600s (10 min) TTL in Redis, but actual TTL was " + ttlSeconds + "s");
    }

    @Test
    @DisplayName("Task 3: Cache stampede - 80 concurrent GETs should trigger only 1 PostgreSQL query")
    void testCacheStampede_concurrentGets() throws Exception {
        Product p = createTestProductInDb("Stampede Laptop", 1500L, 10L);
        Long id = p.getId();
        clearRedisForProduct(id);

        RepoHookConfig.findByIdCallCount.set(0);
        hibernateStats().clear();

        int concurrency = 80;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();

        for (int i = 0; i < concurrency; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return httpGet("/api/products/" + id);
            }));
        }

        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();

        List<HttpResponse<String>> responses = new ArrayList<>();
        for (Future<HttpResponse<String>> f : futures) {
            responses.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();

        for (HttpResponse<String> resp : responses) {
            assertEquals(200, resp.statusCode(), "Expected 200 OK, got " + resp.statusCode() + ": " + resp.body());
            Product returned = objectMapper.readValue(resp.body(), Product.class);
            assertEquals(id, returned.getId());
            assertEquals("Stampede Laptop", returned.getName());
        }

        int findByIdCalls = RepoHookConfig.findByIdCallCount.get();
        long entityLoads = hibernateStats().getEntityLoadCount();

        System.out.println("[STAMPEDE METRIC] Concurrent requests=" + concurrency
                + ", ProductRepository.findById calls=" + findByIdCalls
                + ", Hibernate entityLoadCount=" + entityLoads);

        assertEquals(1, findByIdCalls, "Only 1 request should query PostgreSQL via findById");
        assertEquals(1, entityLoads, "Hibernate should load entity from PostgreSQL only once");
    }

    @Test
    @DisplayName("Task 3b: Lock key should be cleaned up in Redis immediately after GET completes")
    void testCacheStampede_lockReleasedAfterFetch() throws Exception {
        Product p = createTestProductInDb("Lock Cleanup Item", 50L, 3L);
        Long id = p.getId();
        clearRedisForProduct(id);

        HttpResponse<String> res = httpGet("/api/products/" + id);
        assertEquals(200, res.statusCode());

        Boolean colonKeyExists = redisTemplate.hasKey("lock:product:" + id);
        Boolean noColonKeyExists = redisTemplate.hasKey("lock:product" + id);
        Set<String> allMatchingLocks = redisTemplate.keys("lock:product*" + id);

        assertFalse(Boolean.TRUE.equals(colonKeyExists) || Boolean.TRUE.equals(noColonKeyExists),
                "Lock key should be deleted after getProductById finishes, but found keys in Redis: " + allMatchingLocks);
    }

    @Test
    @DisplayName("Task 4: Lock ownership - wrong token cannot release, owner token deletes lock")
    void testLockOwnership_tokenBRejected_tokenAReleases() {
        Long lockId = 888001L;
        clearRedisForProduct(lockId);

        try {
            String tokenA = productCacheService.acquireLock(lockId);
            assertNotNull(tokenA, "tokenA should acquire the lock");

            Set<String> keysBefore = redisTemplate.keys("lock:product*" + lockId);
            assertNotNull(keysBefore);
            assertEquals(1, keysBefore.size(), "Expected 1 lock key in Redis, found: " + keysBefore);
            String actualLockKey = keysBefore.iterator().next();

            // Attempt release with token B
            productCacheService.releaseLock(lockId, "token-B-wrong");
            assertEquals(tokenA, redisTemplate.opsForValue().get(actualLockKey),
                    "Lock must still exist with tokenA after releasing with wrong token B");

            // Release with owner token A
            productCacheService.releaseLock(lockId, tokenA);
            assertNull(redisTemplate.opsForValue().get(actualLockKey),
                    "Lock key '" + actualLockKey + "' should be deleted after releasing with owner tokenA");
        } finally {
            clearRedisForProduct(lockId);
        }
    }

    @Test
    @DisplayName("Task 5: Lock expiry - expired old token must not delete a newly acquired lock")
    void testLockExpiry_oldTokenDoesNotDeleteNewLock() throws Exception {
        Long lockId = 888002L;
        clearRedisForProduct(lockId);

        try {
            String oldToken = productCacheService.acquireLock(lockId);
            assertNotNull(oldToken);

            // Wait for 5s lock TTL to expire
            Thread.sleep(5300);

            String newToken = productCacheService.acquireLock(lockId);
            assertNotNull(newToken, "New caller should acquire lock after TTL expiry");
            assertNotEquals(oldToken, newToken);

            Set<String> keys = redisTemplate.keys("lock:product*" + lockId);
            assertNotNull(keys);
            assertEquals(1, keys.size());
            String actualLockKey = keys.iterator().next();

            // Old owner attempts to release using oldToken
            productCacheService.releaseLock(lockId, oldToken);

            // New lock must remain intact
            assertEquals(newToken, redisTemplate.opsForValue().get(actualLockKey),
                    "New lock should remain intact after old token release attempt");
            assertNull(productCacheService.acquireLock(lockId),
                    "Another caller should still be blocked because new lock is intact");
        } finally {
            clearRedisForProduct(lockId);
        }
    }

    @Test
    @DisplayName("Task 6a: Cache invalidation on product update")
    void testCacheInvalidation_onUpdate() throws Exception {
        Product p = createTestProductInDb("Original Name", 100L, 10L);
        Long id = p.getId();
        clearRedisForProduct(id);

        // 1. Cache product
        HttpResponse<String> initialGet = httpGet("/api/products/" + id);
        assertEquals(200, initialGet.statusCode());
        assertNotNull(redisTemplate.opsForValue().get("product:" + id));

        // 2. Update product
        ProductDetailsDto updateDto = new ProductDetailsDto();
        updateDto.setName("Updated Name");
        updateDto.setPrice(250L);
        updateDto.setStock(50L);

        HttpResponse<String> putRes = httpPut("/api/products/" + id, updateDto);
        assertEquals(200, putRes.statusCode());

        // 3. Verify old cache entry is invalidated
        assertNull(redisTemplate.opsForValue().get("product:" + id),
                "Cache entry product:" + id + " should be invalidated after update");

        // 4. Fetch again and verify updated data
        HttpResponse<String> afterGet = httpGet("/api/products/" + id);
        assertEquals(200, afterGet.statusCode());
        Product after = objectMapper.readValue(afterGet.body(), Product.class);
        assertEquals("Updated Name", after.getName());
        assertEquals(250L, after.getPrice());
        assertEquals(50L, after.getStock());
    }

    @Test
    @DisplayName("Task 6b: Concurrent GET during update should not repopulate cache with stale data")
    void testCacheInvalidation_updateDeleteBeforeSaveRace() throws Exception {
        Product p = createTestProductInDb("Before Race", 100L, 10L);
        Long id = p.getId();
        clearRedisForProduct(id);

        // Warm cache (and clear any leaked lock key to simulate a normal cached entry >5s old)
        assertEquals(200, httpGet("/api/products/" + id).statusCode());
        redisTemplate.delete(List.of("lock:product:" + id, "lock:product" + id));

        CountDownLatch saveEntered = new CountDownLatch(1);
        CountDownLatch allowSaveCommit = new CountDownLatch(1);

        RepoHookConfig.onSave = () -> {
            saveEntered.countDown();
            try {
                allowSaveCommit.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        ProductDetailsDto updateDto = new ProductDetailsDto();
        updateDto.setName("After Race");
        updateDto.setPrice(999L);
        updateDto.setStock(1L);

        Future<HttpResponse<String>> updateFuture = pool.submit(() -> httpPut("/api/products/" + id, updateDto));
        assertTrue(saveEntered.await(5, TimeUnit.SECONDS), "updateProduct should reach repository.save");

        // Concurrent GET arrives after deleteProduct(id) ran, before save() completes!
        Future<HttpResponse<String>> concurrentGetFuture = pool.submit(() -> httpGet("/api/products/" + id));
        Thread.sleep(300);
        allowSaveCommit.countDown();

        HttpResponse<String> putRes = updateFuture.get(10, TimeUnit.SECONDS);
        HttpResponse<String> raceGetRes = concurrentGetFuture.get(10, TimeUnit.SECONDS);
        pool.shutdown();
        RepoHookConfig.onSave = null;

        assertEquals(200, putRes.statusCode());
        assertEquals(200, raceGetRes.statusCode());

        // Subsequent GET should return updated data, NOT stale data cached by concurrentGetFuture
        HttpResponse<String> finalGet = httpGet("/api/products/" + id);
        assertEquals(200, finalGet.statusCode());
        Product finalProduct = objectMapper.readValue(finalGet.body(), Product.class);
        assertEquals("After Race", finalProduct.getName(),
                "Stale data was cached due to delete-before-save race condition! Cached: " + finalProduct);
    }

    @Test
    @DisplayName("Task 6c: Cache invalidation on product deletion")
    void testCacheInvalidation_onDelete() throws Exception {
        Product p = createTestProductInDb("To Be Deleted", 300L, 5L);
        Long id = p.getId();
        clearRedisForProduct(id);

        // 1. Cache product
        HttpResponse<String> initialGet = httpGet("/api/products/" + id);
        assertEquals(200, initialGet.statusCode());
        assertNotNull(redisTemplate.opsForValue().get("product:" + id));

        // 2. Delete product
        HttpResponse<String> deleteRes = httpDelete("/api/products/" + id);
        assertEquals(204, deleteRes.statusCode());

        // 3. Verify cache entry is invalidated
        String cachedAfterDelete = redisTemplate.opsForValue().get("product:" + id);
        assertNull(cachedAfterDelete,
                "Redis cache entry product:" + id + " was NOT invalidated on delete!");

        // 4. Fetch again and verify 404 Not Found
        HttpResponse<String> getAfterDelete = httpGet("/api/products/" + id);
        assertEquals(404, getAfterDelete.statusCode(),
                "Expected 404 after deletion, but got " + getAfterDelete.statusCode() + ": " + getAfterDelete.body());
    }

    @Test
    @DisplayName("Task 7c: Slow DB query exceeding 5s lock TTL breaks stampede protection")
    void testFailure_slowDbQueryExceedsLockTtl() throws Exception {
        Product p = createTestProductInDb("Slow DB Item", 400L, 8L);
        Long id = p.getId();
        clearRedisForProduct(id);

        AtomicInteger slowCallCounter = new AtomicInteger(0);
        CountDownLatch firstDbCallStarted = new CountDownLatch(1);
        RepoHookConfig.findByIdCallCount.set(0);

        RepoHookConfig.onFindById = requestedId -> {
            if (id.equals(requestedId) && slowCallCounter.incrementAndGet() == 1) {
                firstDbCallStarted.countDown();
                try {
                    Thread.sleep(5500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<HttpResponse<String>> req1 = pool.submit(() -> httpGet("/api/products/" + id));
        assertTrue(firstDbCallStarted.await(5, TimeUnit.SECONDS));

        // Start second request while first is still inside 5.5s DB query
        Future<HttpResponse<String>> req2 = pool.submit(() -> httpGet("/api/products/" + id));

        HttpResponse<String> res1 = req1.get(15, TimeUnit.SECONDS);
        HttpResponse<String> res2 = req2.get(15, TimeUnit.SECONDS);
        pool.shutdown();
        RepoHookConfig.onFindById = null;

        assertEquals(200, res1.statusCode());
        assertEquals(200, res2.statusCode());

        int dbQueries = RepoHookConfig.findByIdCallCount.get();
        System.out.println("[SLOW DB METRIC] Concurrent requests=2, findById calls=" + dbQueries);
        assertEquals(1, dbQueries,
                "Expected only 1 DB query, but slow query (>5s TTL) allowed " + dbQueries + " DB queries!");
    }

    @Test
    @Timeout(value = 8, unit = TimeUnit.SECONDS)
    @DisplayName("Task 7e: Concurrent requests for non-existent product should not block on unreleased locks or stampede DB")
    void testFailure_nonExistentProductConcurrent() throws Exception {
        Long missingId = 999999L;
        clearRedisForProduct(missingId);

        RepoHookConfig.findByIdCallCount.set(0);
        int concurrency = 5;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);

        List<Future<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(2, TimeUnit.SECONDS);
                return httpGet("/api/products/" + missingId);
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        for (Future<HttpResponse<String>> f : futures) {
            HttpResponse<String> res = f.get(7, TimeUnit.SECONDS);
            assertEquals(404, res.statusCode());
        }
        pool.shutdown();

        int findByIdCalls = RepoHookConfig.findByIdCallCount.get();
        assertEquals(1, findByIdCalls,
                "Expected negative caching / single DB check for missing product, but hit DB " + findByIdCalls + " times");
    }

    @Test
    @DisplayName("Task 6d: Transaction rollback does not prematurely invalidate Redis cache")
    void testCacheInvalidation_rollbackDoesNotEvictCache() throws Exception {
        Product p = createTestProductInDb("Before Rollback", 100L, 10L);
        Long id = p.getId();
        clearRedisForProduct(id);

        // Warm cache
        assertEquals(200, httpGet("/api/products/" + id).statusCode());
        assertNotNull(redisTemplate.opsForValue().get("product:" + id));

        // Force DB failure during save to trigger rollback
        RepoHookConfig.onSave = () -> {
            throw new RuntimeException("Simulated DB failure");
        };

        ProductDetailsDto updateDto = new ProductDetailsDto();
        updateDto.setName("Should Rollback");
        updateDto.setPrice(500L);
        updateDto.setStock(1L);

        HttpResponse<String> putRes = httpPut("/api/products/" + id, updateDto);
        RepoHookConfig.onSave = null;
        assertEquals(500, putRes.statusCode());

        String cached = redisTemplate.opsForValue().get("product:" + id);
        assertNotNull(cached, "Cache should remain intact when DB transaction rolls back");
        assertTrue(cached.contains("Before Rollback"));
    }
}
