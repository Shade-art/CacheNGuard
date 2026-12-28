package org.projects.cachenguard;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.repository.ProductRepository;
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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.jpa.properties.hibernate.generate_statistics=true",
                "spring.jpa.show-sql=false",
                "spring.data.redis.timeout=2s",
                "spring.main.banner-mode=off",
                "logging.level.root=ERROR",
                "logging.level.org.projects.cachenguard=ERROR"
        }
)
@Import(ScenarioVerificationIntegrationTest.RepoHookConfig.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ScenarioVerificationIntegrationTest {

    private static final String REDIS_CONTAINER = "cachenguard-redis";

    @TestConfiguration
    static class RepoHookConfig {
        static final AtomicInteger findByIdCallCount = new AtomicInteger(0);
        static volatile Consumer<Long> onFindById = null;
        static volatile Runnable onSave = null;

        @Bean
        static BeanPostProcessor scenarioRepoHookPostProcessor() {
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
    private EntityManagerFactory entityManagerFactory;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final List<Long> createdProductIds = new ArrayList<>();

    private Statistics hibernateStats() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private Product seedProduct(String name, long price, long stock) {
        Product p = new Product();
        p.setName(name);
        p.setPrice(price);
        p.setStock(stock);
        Product saved = productRepository.save(p);
        createdProductIds.add(saved.getId());
        return saved;
    }

    private void clearRedisKeys(Long id) {
        redisTemplate.delete(List.of("product:" + id, "lock:product:" + id));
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
            try {
                clearRedisKeys(id);
            } catch (Exception ignored) {
                // Redis might be intentionally stopped during failure tests before restart
            }
            if (productRepository.existsById(id)) {
                productRepository.deleteById(id);
            }
        }
        createdProductIds.clear();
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

    private String runDockerCommand(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!output.isEmpty()) {
                    output.append('\n');
                }
                output.append(line);
            }
        }
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("Command " + String.join(" ", command)
                    + " failed (exit=" + exitCode + "): " + output);
        }
        return output.toString().trim();
    }

    private void waitForRedisHealthy() throws Exception {
        long deadline = System.currentTimeMillis() + 20_000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                String pong = redisTemplate.getConnectionFactory().getConnection().ping();
                if ("PONG".equalsIgnoreCase(pong)) {
                    return;
                }
            } catch (Exception ignored) {
                // Retry until Redis finishes booting
            }
            Thread.sleep(250);
        }
        fail("Redis container did not recover within 20s");
    }

    @Test
    @Order(1)
    @DisplayName("Scenario 1: 200 parallel requests on a cold key produce exactly 1 DB hit")
    void scenario1_200ParallelRequestsColdKey() throws Exception {
        Product seeded = seedProduct("Stampede Stress SSD", 299L, 25L);
        Long id = seeded.getId();
        clearRedisKeys(id);
        assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey("product:" + id)), "Cache key must start cold");

        RepoHookConfig.findByIdCallCount.set(0);
        hibernateStats().clear();

        int concurrency = 200;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>(concurrency);

        for (int i = 0; i < concurrency; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return httpGet("/api/products/" + id);
            }));
        }

        assertTrue(ready.await(15, TimeUnit.SECONDS), "All 200 worker threads should be ready");
        long startedNanos = System.nanoTime();
        start.countDown();

        int okCount = 0;
        for (Future<HttpResponse<String>> future : futures) {
            HttpResponse<String> resp = future.get(30, TimeUnit.SECONDS);
            assertEquals(200, resp.statusCode(), "Unexpected status: " + resp.statusCode() + " body=" + resp.body());
            Product returned = objectMapper.readValue(resp.body(), Product.class);
            assertEquals(id, returned.getId());
            assertEquals("Stampede Stress SSD", returned.getName());
            okCount++;
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        pool.shutdown();

        int dbFindByIdCalls = RepoHookConfig.findByIdCallCount.get();
        long hibernateEntityLoads = hibernateStats().getEntityLoadCount();
        String cachedValue = redisTemplate.opsForValue().get("product:" + id);
        Long ttlSeconds = redisTemplate.getExpire("product:" + id, TimeUnit.SECONDS);
        Boolean lockStillHeld = redisTemplate.hasKey("lock:product:" + id);

        assertEquals(concurrency, okCount);
        assertEquals(1, dbFindByIdCalls, "Expected exactly 1 ProductRepository.findById call");
        assertEquals(1, hibernateEntityLoads, "Expected exactly 1 Hibernate entity load");
        assertNotNull(cachedValue, "Redis should be populated with product:" + id);
        assertNotNull(ttlSeconds);
        assertTrue(ttlSeconds > 550 && ttlSeconds <= 600, "Expected ~600s TTL, got " + ttlSeconds);
        assertFalse(Boolean.TRUE.equals(lockStillHeld), "Distributed lock should be released");

        System.out.printf(
                """
                [SCENARIO 1 REPORT] 200 Parallel Requests on Cold Key
                  Target Endpoint       : GET /api/products/%d
                  Initial Cache State   : COLD (product:%d absent in Redis)
                  Parallel Requests     : %d/200 -> 200 OK (0 errors, %d ms)
                  PostgreSQL findById   : %d call
                  Hibernate Entity Load : %d query
                  Redis Cache Populated : product:%d (TTL=%ds)
                  Distributed Lock      : lock:product:%d released=true
                %n""",
                id, id, okCount, elapsedMs, dbFindByIdCalls, hibernateEntityLoads, id, ttlSeconds, id
        );
    }

    @Test
    @Order(2)
    @DisplayName("Scenario 2: Update then read never serves stale data beyond documented window (0 ms post-commit)")
    void scenario2_updateThenReadConsistency() throws Exception {
        Product seeded = seedProduct("Mechanical Keyboard V1", 120L, 10L);
        Long id = seeded.getId();
        clearRedisKeys(id);

        // 1. Warm Redis cache with V1
        HttpResponse<String> warmResp = httpGet("/api/products/" + id);
        assertEquals(200, warmResp.statusCode());
        Product warmProduct = objectMapper.readValue(warmResp.body(), Product.class);
        assertEquals("Mechanical Keyboard V1", warmProduct.getName());
        assertNotNull(redisTemplate.opsForValue().get("product:" + id));

        // 2. Update product -> V2 (evicts cache on AFTER_COMMIT)
        ProductDetailsDto v2Dto = new ProductDetailsDto();
        v2Dto.setName("Mechanical Keyboard V2");
        v2Dto.setPrice(240L);
        v2Dto.setStock(25L);

        HttpResponse<String> putResp = httpPut("/api/products/" + id, v2Dto);
        assertEquals(200, putResp.statusCode());

        // Cache must already be evicted immediately after PUT commits
        String cacheAfterPut = redisTemplate.opsForValue().get("product:" + id);
        assertNull(cacheAfterPut, "Expected immediate post-commit eviction of product:" + id);

        // 3. Immediate sequential reads must never return V1
        int readIterations = 10;
        int staleReads = 0;
        for (int i = 0; i < readIterations; i++) {
            HttpResponse<String> getResp = httpGet("/api/products/" + id);
            assertEquals(200, getResp.statusCode());
            Product fetched = objectMapper.readValue(getResp.body(), Product.class);
            if (!"Mechanical Keyboard V2".equals(fetched.getName()) || fetched.getPrice() != 240L) {
                staleReads++;
            }
        }
        assertEquals(0, staleReads, "Detected stale reads after PUT commit");

        // 4. Concurrent GET racing an in-flight PUT must not repopulate cache with stale V2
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

        ProductDetailsDto v3Dto = new ProductDetailsDto();
        v3Dto.setName("Mechanical Keyboard V3");
        v3Dto.setPrice(310L);
        v3Dto.setStock(15L);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<HttpResponse<String>> updateFuture = pool.submit(() -> httpPut("/api/products/" + id, v3Dto));
        assertTrue(saveEntered.await(5, TimeUnit.SECONDS), "PUT should enter repository.save");

        Future<HttpResponse<String>> concurrentGetFuture = pool.submit(() -> httpGet("/api/products/" + id));
        Thread.sleep(250);
        allowSaveCommit.countDown();

        assertEquals(200, updateFuture.get(10, TimeUnit.SECONDS).statusCode());
        assertEquals(200, concurrentGetFuture.get(10, TimeUnit.SECONDS).statusCode());
        pool.shutdown();
        RepoHookConfig.onSave = null;

        HttpResponse<String> postRaceGet = httpGet("/api/products/" + id);
        assertEquals(200, postRaceGet.statusCode());
        Product postRaceProduct = objectMapper.readValue(postRaceGet.body(), Product.class);
        assertEquals("Mechanical Keyboard V3", postRaceProduct.getName());
        assertEquals(310L, postRaceProduct.getPrice());

        System.out.printf(
                """
                [SCENARIO 2 REPORT] Update Then Read Consistency
                  Product ID            : %d
                  Warm Cache Read       : GET -> 200 OK ("Mechanical Keyboard V1")
                  Update Commit         : PUT -> 200 OK ("Mechanical Keyboard V2", price=240)
                  Post-Commit Eviction  : product:%d evicted=true (0 ms stale window)
                  Immediate Reads (x%d) : %d/10 returned V2 (staleReads=%d)
                  Concurrent PUT+GET    : PUT V3 + in-flight GET -> final GET returned V3 (no stale repopulation)
                %n""",
                id, id, readIterations, readIterations - staleReads, staleReads
        );
    }

    @Test
    @Order(3)
    @DisplayName("Scenario 3: Kill Redis mid-test and API still answers from PostgreSQL")
    void scenario3_killRedisMidTestFallbackToPostgres() throws Exception {
        Product seeded = seedProduct("Resilient Monitor", 450L, 12L);
        Long id = seeded.getId();
        clearRedisKeys(id);

        // 1. Verify Redis is alive and serves cached product with 0 DB hits
        assertEquals("PONG", redisTemplate.getConnectionFactory().getConnection().ping());
        assertEquals(200, httpGet("/api/products/" + id).statusCode());
        assertNotNull(redisTemplate.opsForValue().get("product:" + id));

        RepoHookConfig.findByIdCallCount.set(0);
        HttpResponse<String> cachedHitResp = httpGet("/api/products/" + id);
        assertEquals(200, cachedHitResp.statusCode());
        assertEquals(0, RepoHookConfig.findByIdCallCount.get(), "Warm cache hit should skip PostgreSQL");

        try {
            // 2. Kill Redis container mid-test
            String killedId = runDockerCommand("kill", REDIS_CONTAINER);
            Throwable redisFailure = assertThrows(Exception.class,
                    () -> redisTemplate.getConnectionFactory().getConnection().ping(),
                    "Redis should be unreachable after docker kill");

            // 3. API must fall back to PostgreSQL cleanly
            RepoHookConfig.findByIdCallCount.set(0);
            hibernateStats().clear();

            HttpResponse<String> fallbackGetResp = httpGet("/api/products/" + id);
            assertEquals(200, fallbackGetResp.statusCode(),
                    "GET should succeed from PostgreSQL while Redis is dead, got " + fallbackGetResp.statusCode());
            Product fallbackProduct = objectMapper.readValue(fallbackGetResp.body(), Product.class);
            assertEquals("Resilient Monitor", fallbackProduct.getName());
            assertEquals(450L, fallbackProduct.getPrice());

            int dbHitsDuringOutage = RepoHookConfig.findByIdCallCount.get();
            long hibernateLoadsDuringOutage = hibernateStats().getEntityLoadCount();
            assertEquals(1, dbHitsDuringOutage, "GET during Redis outage should query PostgreSQL once");
            assertEquals(1, hibernateLoadsDuringOutage, "Hibernate should load entity from PostgreSQL once");

            // 4. Write + subsequent read while Redis remains dead must also succeed
            ProductDetailsDto updateDto = new ProductDetailsDto();
            updateDto.setName("Resilient Monitor Pro");
            updateDto.setPrice(520L);
            updateDto.setStock(8L);

            HttpResponse<String> outagePutResp = httpPut("/api/products/" + id, updateDto);
            assertEquals(200, outagePutResp.statusCode(), "PUT should commit even when Redis is unreachable");

            HttpResponse<String> afterPutGetResp = httpGet("/api/products/" + id);
            assertEquals(200, afterPutGetResp.statusCode());
            Product updatedFallback = objectMapper.readValue(afterPutGetResp.body(), Product.class);
            assertEquals("Resilient Monitor Pro", updatedFallback.getName());
            assertEquals(520L, updatedFallback.getPrice());

            String redisErrName = redisFailure.getCause() != null
                    ? redisFailure.getCause().getClass().getSimpleName()
                    : redisFailure.getClass().getSimpleName();

            System.out.printf(
                    """
                    [SCENARIO 3 REPORT] Kill Redis Mid-Test -> PostgreSQL Fallback
                      Product ID            : %d
                      Pre-Kill Cache Hit    : GET /api/products/%d -> 200 OK (Redis HIT, findById=0)
                      Fault Injected        : docker kill %s (container stopped: %s)
                      Redis Health Probe    : UNREACHABLE (%s)
                      GET During Outage     : 200 OK ("Resilient Monitor", PostgreSQL findById=%d, entityLoads=%d)
                      PUT During Outage     : 200 OK ("Resilient Monitor Pro", committed with Redis down)
                      Post-PUT GET (Outage) : 200 OK ("Resilient Monitor Pro", price=520 from PostgreSQL)
                    %n""",
                    id, id, REDIS_CONTAINER, killedId, redisErrName, dbHitsDuringOutage, hibernateLoadsDuringOutage
            );
        } finally {
            runDockerCommand("start", REDIS_CONTAINER);
            waitForRedisHealthy();
        }
    }
}
