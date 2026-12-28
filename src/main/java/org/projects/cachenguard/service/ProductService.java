package org.projects.cachenguard.service;

import jakarta.annotation.PreDestroy;
import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.event.ProductChangedEvent;
import org.projects.cachenguard.exception.CacheLockTimeoutException;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

@Slf4j
@Service
public class ProductService {

    private static final int MAX_LOCK_ATTEMPTS = 20;
    private static final long MIN_RETRY_BACKOFF_MS = 75L;
    private static final long MAX_RETRY_BACKOFF_MS = 125L;
    private static final Duration LOCK_RENEWAL_TTL = Duration.ofSeconds(5);
    private static final long LOCK_RENEWAL_INTERVAL_SECONDS = 2L;

    ProductRepository productRepository;
    ProductCacheService productCacheService;
    private final ApplicationEventPublisher eventPublisher;
    private final ConcurrentMap<Long, CompletableFuture<Product>> inFlightLookups = new ConcurrentHashMap<>();
    private final ScheduledExecutorService lockWatchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cache-lock-watchdog");
        t.setDaemon(true);
        return t;
    });

    ProductService(ProductRepository productRepository, ProductCacheService productCacheService, ApplicationEventPublisher eventPublisher) {
        this.productRepository = productRepository;
        this.productCacheService = productCacheService;
        this.eventPublisher = eventPublisher;
    }

    @PreDestroy
    void shutdownWatchdog() {
        lockWatchdog.shutdownNow();
    }

    public Product getProductById(Long id) {
        // 1. Fast path: check Redis before coalescing
        try {
            Product cached = readFromCacheOrThrowIfMarkedMissing(id);
            if (cached != null) {
                return cached;
            }
        } catch (DataAccessException ex) {
            log.warn("Redis unavailable during initial read for product {}, falling back to PostgreSQL", id, ex);
            return fetchFromDatabase(id);
        }

        // 2. Singleflight: coalesce concurrent cache-miss requests inside this JVM
        CompletableFuture<Product> newFuture = new CompletableFuture<>();
        CompletableFuture<Product> existingFuture = inFlightLookups.putIfAbsent(id, newFuture);
        if (existingFuture != null) {
            return awaitInFlightLookup(existingFuture);
        }

        try {
            Product result = fetchWithDistributedLock(id);
            newFuture.complete(result);
            return result;
        } catch (Throwable t) {
            newFuture.completeExceptionally(t);
            throw t;
        } finally {
            inFlightLookups.remove(id, newFuture);
        }
    }

    private Product awaitInFlightLookup(CompletableFuture<Product> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for in-flight product lookup", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException("In-flight product lookup failed", cause);
        }
    }

    private record LockOrProduct(String token, Product product) {}

    private Product fetchWithDistributedLock(Long id) {
        LockOrProduct attempt;
        try {
            attempt = acquireLockOrCachedProduct(id);
        } catch (DataAccessException ex) {
            log.warn("Redis unavailable while acquiring lock for product {}, falling back to PostgreSQL", id, ex);
            return fetchFromDatabase(id);
        }

        if (attempt.product() != null) {
            return attempt.product();
        }

        String token = attempt.token();
        if (token == null) {
            throw new CacheLockTimeoutException(id);
        }

        ScheduledFuture<?> renewalTask = lockWatchdog.scheduleAtFixedRate(
                () -> safeExtendLock(id, token),
                LOCK_RENEWAL_INTERVAL_SECONDS,
                LOCK_RENEWAL_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );

        try {
            // Double-check Redis after acquiring the lock
            try {
                Product cached = readFromCacheOrThrowIfMarkedMissing(id);
                if (cached != null) {
                    return cached;
                }
            } catch (DataAccessException ex) {
                log.warn("Redis unavailable during double-check for product {}, falling back to PostgreSQL", id, ex);
                return fetchFromDatabase(id);
            }

            // Fetch from PostgreSQL
            Product product = productRepository.findById(id).orElse(null);
            if (product == null) {
                safeCacheMissingProduct(id);
                throw new ProductNotFoundException(id);
            }

            safeCacheProduct(product);
            return product;
        } finally {
            renewalTask.cancel(false);
            safeReleaseLock(id, token);
        }
    }

    private LockOrProduct acquireLockOrCachedProduct(Long id) {
        String token = productCacheService.acquireLock(id);
        if (token != null) {
            return new LockOrProduct(token, null);
        }

        for (int i = 0; i < MAX_LOCK_ATTEMPTS; i++) {
            try {
                long sleepMs = ThreadLocalRandom.current().nextLong(MIN_RETRY_BACKOFF_MS, MAX_RETRY_BACKOFF_MS + 1);
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Interrupted while waiting for lock", e);
            }

            Product cached = readFromCacheOrThrowIfMarkedMissing(id);
            if (cached != null) {
                return new LockOrProduct(null, cached);
            }

            token = productCacheService.acquireLock(id);
            if (token != null) {
                return new LockOrProduct(token, null);
            }
        }
        return new LockOrProduct(null, null);
    }

    private Product readFromCacheOrThrowIfMarkedMissing(Long id) {
        Product product = productCacheService.getProduct(id);
        if (product != null) {
            return product;
        }
        if (productCacheService.isProductMarkedMissing(id)) {
            throw new ProductNotFoundException(id);
        }
        return null;
    }

    private Product fetchFromDatabase(Long id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
    }

    private void safeCacheProduct(Product product) {
        try {
            productCacheService.cacheProduct(product);
        } catch (DataAccessException ex) {
            log.warn("Failed to cache product {} in Redis", product.getId(), ex);
        }
    }

    private void safeCacheMissingProduct(Long id) {
        try {
            productCacheService.cacheMissingProduct(id);
        } catch (DataAccessException ex) {
            log.warn("Failed to cache missing marker for product {} in Redis", id, ex);
        }
    }

    private void safeExtendLock(Long id, String token) {
        try {
            productCacheService.extendLock(id, token, LOCK_RENEWAL_TTL);
        } catch (DataAccessException ex) {
            log.debug("Failed to extend Redis lock for product {}", id, ex);
        }
    }

    private void safeReleaseLock(Long id, String token) {
        try {
            productCacheService.releaseLock(id, token);
        } catch (DataAccessException ex) {
            log.warn("Failed to release Redis lock for product {}", id, ex);
        }
    }

    public List<Product> getAllProducts() {
        return productRepository.findAll();
    }

    public Product addProduct(ProductDetailsDto productDetails) {
        Product newProduct = new Product();
        applyProductDetails(newProduct, productDetails);
        Product saved = productRepository.save(newProduct);
        safeDeleteCache(saved.getId());
        return saved;
    }

    public List<Product> createProducts(List<ProductDetailsDto> productListDto) {
        List<Product> list = new ArrayList<>();
        for (ProductDetailsDto productDetails : productListDto) {
            Product newProduct = new Product();
            applyProductDetails(newProduct, productDetails);
            list.add(newProduct);
        }
        productRepository.saveAll(list);
        return list;
    }

    @Transactional
    public Product updateProduct(Long id, ProductDetailsDto productDetails) {
        Product existingProduct = productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
        applyProductDetails(existingProduct, productDetails);
        Product updatedProduct = productRepository.save(existingProduct);
        eventPublisher.publishEvent(new ProductChangedEvent(id));
        return updatedProduct;
    }

    @Transactional
    public void deleteProduct(Long id) {
        Product existingProduct = productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
        productRepository.delete(existingProduct);
        eventPublisher.publishEvent(new ProductChangedEvent(id));
    }

    private void safeDeleteCache(Long id) {
        try {
            productCacheService.deleteProduct(id);
        } catch (DataAccessException ex) {
            log.warn("Failed to clear Redis cache for product {}", id, ex);
        }
    }

    private void applyProductDetails(Product product, ProductDetailsDto productDetails) {
        product.setName(productDetails.getName());
        product.setPrice(productDetails.getPrice());
        product.setStock(productDetails.getStock());
    }
}
