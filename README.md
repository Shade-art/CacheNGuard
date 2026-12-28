# CacheNGuard

A production-oriented Spring Boot backend demonstrating **Redis Cache-Aside**, **Cache Stampede Protection**, **Transactional Cache Invalidation**, **Negative Caching**, and **Graceful Degradation** over PostgreSQL and Redis.

## Tech Stack
- **Backend:** Java 21, Spring Boot 4.2.1 (Web MVC, Data JPA, Data Redis, Validation, Lombok)
- **Database & Cache:** PostgreSQL 18, Redis 7 (AOF enabled), RedisInsight
- **Testing:** JUnit 5, Mockito, Spring Boot Test (`@SpringBootTest` against live Redis & PostgreSQL)
- **Containerization:** Docker Compose

---

## Architecture & Core Features

### 1. Two-Layer Cache Stampede Protection (`ProductService` + `ProductCacheService`)
On `GET /api/products/{id}`:
1. **Fast Cache Read:** Checks Redis (`product:{id}`) first (10-minute TTL). Also checks for a short-lived negative cache marker (`"__NULL__"`, 60s TTL) to throw `404` without hitting PostgreSQL.
2. **In-JVM Singleflight (`ConcurrentMap<Long, CompletableFuture<Product>>`):** Coalesces concurrent cache-miss requests for the same `id` inside the same application instance so only one leader thread contends for the distributed lock.
3. **Redis Distributed Lock (`SET NX` + Ownership Token):** Acquires `lock:product:{id}` with a 5-second TTL using `setIfAbsent(key, token, Duration.ofSeconds(5))` and null-safe `Boolean.TRUE.equals(...)`. Waiting callers retry up to 20 times with randomized jitter (`75–125 ms`) and return `503 Service Unavailable` (`CacheLockTimeoutException`) if exhausted.
4. **Lua Watchdog Lease Renewal:** While fetching from PostgreSQL, a daemon `ScheduledExecutorService` atomically renews the lock TTL every 2 seconds via Lua (`PEXPIRE` only if the ownership token matches) so slow DB queries don't lose the lock mid-flight.
5. **Double-Checked Locking & Atomic Lock Release:** Re-checks Redis after acquiring the lock, fetches from PostgreSQL on miss, caches the product (or negative marker if absent), and releases the lock in `finally` using an atomic Lua `GET` + `DEL` ownership script.

### 2. Transactional Post-Commit Cache Invalidation
- `updateProduct` and `deleteProduct` load the entity directly from PostgreSQL inside a `@Transactional` boundary and publish `ProductChangedEvent(id)`.
- `ProductCacheInvalidationListener` (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`) evicts `product:{id}` **only after the database transaction commits**, preventing both stale cache repopulation and premature eviction on transaction rollback.

### 3. Graceful Degradation on Redis Outage
- If Redis is unavailable during reads or lock acquisition, `ProductService` catches `DataAccessException` and falls back directly to PostgreSQL.
- If Redis is unavailable during post-commit cache invalidation, `ProductCacheInvalidationListener` logs a warning without failing the committed `PUT`/`DELETE` response.

---

## Latency Proof: Cache Miss vs. Cache Hit (`GET /api/products/678`)

### Cache Miss — PostgreSQL Fetch + Redis Populate (**416 ms**)
![Cache Miss 416 ms](REPORTS%20SS/CNG/Screenshot%202026-12-27%20at%203.42.37%E2%80%AFPM.png)

### Cache Hit — Served Directly from Redis (**9 ms**, ~46× faster)
![Cache Hit 9 ms](REPORTS%20SS/CNG/Screenshot%202026-12-27%20at%203.42.49%E2%80%AFPM.png)

---

## Scenario Verification Reports (`ScenarioVerificationIntegrationTest`)

### 1. 200 Parallel Requests on a Cold Key → 1 DB Hit
200 concurrent `GET /api/products/{id}` requests on a cold key coalesce into a single PostgreSQL query (`ProductRepository.findById = 1`, Hibernate `entityLoadCount = 1`) and populate Redis (`product:{id}`) with the distributed lock cleanly released.
![Scenario 1: 200 Parallel Requests on Cold Key](REPORTS%20SS/CNG/scenario-1-200-parallel-cold-key.png)

### 2. Update Then Read Consistency (0 ms Post-Commit Stale Window)
`PUT /api/products/{id}` evicts `product:{id}` on `AFTER_COMMIT`, immediate reads return the updated record (`0` stale reads across `10/10` requests), and concurrent reads racing an in-flight update never repopulate stale data.
![Scenario 2: Update Then Read Consistency](REPORTS%20SS/CNG/scenario-2-update-then-read.png)

### 3. Kill Redis Mid-Test → PostgreSQL Fallback
Killing `cachenguard-redis` (`docker kill cachenguard-redis`) mid-test leaves Redis unreachable, while `GET` and `PUT` endpoints continue returning `200 OK` directly from PostgreSQL.
![Scenario 3: Kill Redis Mid-Test Fallback](REPORTS%20SS/CNG/scenario-3-kill-redis-mid-test.png)

---

## REST API (`ProductController` — `/api/products`)

| Method | Endpoint | Description | Responses |
|---|---|---|---|
| `GET` | `/api/products` | List all products from PostgreSQL | `200 OK` |
| `GET` | `/api/products/{id}` | Fetch product via cache-aside + stampede guard | `200 OK`, `404 Not Found`, `503 Service Unavailable` |
| `POST` | `/api/products` | Create a single product | `200 OK`, `400 Bad Request` |
| `POST` | `/api/products/bulk` | Bulk-create multiple products | `200 OK`, `400 Bad Request` |
| `PUT` | `/api/products/{id}` | Update product & invalidate cache after commit | `200 OK`, `400 Bad Request`, `404 Not Found` |
| `DELETE` | `/api/products/{id}` | Delete product & invalidate cache after commit | `204 No Content`, `404 Not Found` |

---

## Verification & Test Coverage

The test suite (**41/41 passing**) covers unit tests and live Redis 7 + PostgreSQL 18 integration tests:
- **Cache-Aside & TTL:** Verifies DB query on miss, Redis population (`10 min` TTL), and 0 DB queries on subsequent hits.
- **Stampede Protection (80 & 200 Concurrent Requests):** Both 80-thread (`CacheAndStampedeIntegrationTest`) and 200-thread (`ScenarioVerificationIntegrationTest`) simultaneous `GET /api/products/{id}` bursts on a cold key trigger **1** PostgreSQL query (`ProductRepository.findById` = 1, Hibernate `entityLoadCount` = 1).
- **Lock Ownership & Expiry:** Verifies wrong tokens cannot release a lock, owner tokens delete it cleanly, and expired old tokens never delete a newly acquired lock.
- **Slow DB Query (>5s TTL):** Verifies Singleflight + Lua watchdog keeps PostgreSQL queries at **1** and returns `200 OK` for concurrent readers.
- **Cache Invalidation & Rollback Safety:** Verifies eviction after `PUT`/`DELETE`, absence of stale repopulation under concurrent reads, and cache preservation on DB rollback.
- **Failure Resilience & Live Redis Kill:** Verifies negative caching for concurrent missing-ID requests (`1` DB query across 5 concurrent requests), `null` `setIfAbsent` safety, thread interruption handling, and live PostgreSQL fallback when `cachenguard-redis` is killed mid-test (`docker kill` / `docker start`).

---

## Running Locally

1. Configure `DB_PASSWORD` (used by both `compose.yaml` and `application.properties`), e.g. in `.env`:
   ```bash
   DB_PASSWORD=your_postgres_password
   ```
2. Start PostgreSQL, Redis 7, and RedisInsight:
   ```bash
   docker compose up -d
   ```
3. Run the application:
   ```bash
   set -a && source .env && set +a
   ./mvnw spring-boot:run
   ```
4. Run all unit and integration tests (requires Docker containers running):
   ```bash
   set -a && source .env && set +a
   ./mvnw test
   ```
