# CacheNGuard

A Spring Boot service backed by PostgreSQL and Redis (work in progress).

## Tech Stack
- **Backend:** Java 21, Spring Boot 4.2.1 (Web MVC, Data JPA, Data Redis, Validation, Lombok)
- **Database & Cache:** PostgreSQL 18, Redis 7 (AOF enabled), RedisInsight
- **Containerization:** Docker Compose

## Progress So Far

### 1. Infrastructure & Configuration
- Configured Docker Compose services in `compose.yaml` for PostgreSQL, Redis, and RedisInsight with persistent volumes and health checks.
- Set up `application.properties` for the PostgreSQL datasource, Hibernate schema auto-update (`ddl-auto=update`), and Redis connection settings.

### 2. Data Layer & DTOs
- Created the `Product` JPA entity (`id`, `name`, `price`, `stock`, `updatedAt`) with `@PrePersist` and `@PreUpdate` lifecycle hooks for automatic timestamping.
- Added `ProductRepository` extending `JpaRepository<Product, Long>`.
- Defined `ProductDetailsDto` with `@NotNull` validation constraints.

### 3. Service, REST API & Error Handling
- Implemented `ProductService` for listing, fetching by ID, and creating products.
- Exposed endpoints in `ProductController` under `/products`:
  - `GET /products` — list all products
  - `GET /products/{id}` — retrieve a product by ID
  - `POST /products` — create a new product
- Added `ProductNotFoundException` and `GlobalExceptionHandler` (`@RestControllerAdvice`) to return `404 Not Found` when a product is missing.

## Next Steps
- Implement Redis caching and cache-guard logic in the service layer.

## Running Locally
Set `POSTGRES_PASSWORD` (for Docker Compose) and `DB_PASSWORD` (for Spring Boot), then start the dependencies and application:

```bash
docker compose up -d
./mvnw spring-boot:run
```
