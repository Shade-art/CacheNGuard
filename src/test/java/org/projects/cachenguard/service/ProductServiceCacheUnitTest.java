package org.projects.cachenguard.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.event.ProductChangedEvent;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceCacheUnitTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private ProductCacheService mockCacheService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private ProductService productService;

    @BeforeEach
    void setUp() {
        productService = new ProductService(productRepository, mockCacheService, eventPublisher);
    }

    private Product sampleProduct(Long id, String name) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setPrice(100L);
        p.setStock(10L);
        return p;
    }

    @Test
    @DisplayName("Unit: Cache hit returns cached product without querying PostgreSQL")
    void cacheHit_skipsDatabase() {
        Product cached = sampleProduct(1L, "Cached Item");
        when(mockCacheService.getProduct(1L)).thenReturn(cached);

        Product result = productService.getProductById(1L);

        assertEquals("Cached Item", result.getName());
        verify(productRepository, never()).findById(any());
        verify(mockCacheService, never()).acquireLock(any());
    }

    @Test
    @DisplayName("Unit: Double-checked locking skips DB if cache was populated before lock acquired")
    void doubleCheck_skipsDatabaseWhenPopulatedAfterLock() {
        Product cachedAfterLock = sampleProduct(1L, "Populated By Winner");
        when(mockCacheService.getProduct(1L)).thenReturn(null, cachedAfterLock);
        when(mockCacheService.acquireLock(1L)).thenReturn("token-1");

        Product result = productService.getProductById(1L);

        assertEquals("Populated By Winner", result.getName());
        verify(productRepository, never()).findById(any());
        verify(mockCacheService).releaseLock(1L, "token-1");
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    @DisplayName("Unit: Retry loop when lock is never acquired is bounded (~2s) instead of hanging")
    void getProductById_boundedRetriesWhenLockNeverAcquired() {
        when(mockCacheService.getProduct(1L)).thenReturn(null);
        when(mockCacheService.acquireLock(1L)).thenReturn(null);

        assertThrows(RuntimeException.class, () -> productService.getProductById(1L));
    }

    @Test
    @DisplayName("Unit: Failure scenario - Redis unavailable falls back to PostgreSQL instead of failing")
    void redisUnavailable_fallsBackToPostgres() {
        Product dbProduct = sampleProduct(1L, "Fallback DB Product");
        when(mockCacheService.getProduct(1L))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        lenient().when(productRepository.findById(1L)).thenReturn(Optional.of(dbProduct));

        Product result = productService.getProductById(1L);
        assertEquals("Fallback DB Product", result.getName());
    }

    @Test
    @DisplayName("Unit: Failure scenario - PostgreSQL unavailable on cache hit still serves cached product")
    void postgresUnavailable_cacheHitStillWorks() {
        Product cached = sampleProduct(1L, "Cached Product");
        when(mockCacheService.getProduct(1L)).thenReturn(cached);

        Product result = productService.getProductById(1L);
        assertEquals(1L, result.getId());
    }

    @Test
    @DisplayName("Unit: Failure scenario - PostgreSQL unavailable on cache miss releases lock and fails")
    void postgresUnavailable_cacheMissReleasesLock() {
        when(mockCacheService.getProduct(1L)).thenReturn(null);
        when(mockCacheService.acquireLock(1L)).thenReturn("token-db-fail");
        when(productRepository.findById(1L))
                .thenThrow(new DataAccessResourceFailureException("PostgreSQL down"));

        assertThrows(DataAccessResourceFailureException.class, () -> productService.getProductById(1L));
        verify(mockCacheService).releaseLock(1L, "token-db-fail");
    }

    @Test
    @DisplayName("Unit: Failure scenario - Thread interrupted while waiting for lock preserves interrupt flag")
    void interruptedWhileWaitingForLock() throws Exception {
        when(mockCacheService.getProduct(1L)).thenReturn(null);
        when(mockCacheService.acquireLock(1L)).thenReturn(null);

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> interruptedFlagPreserved = new AtomicReference<>(false);
        CountDownLatch started = new CountDownLatch(1);

        Thread worker = new Thread(() -> {
            started.countDown();
            try {
                productService.getProductById(1L);
            } catch (Throwable t) {
                thrown.set(t);
                interruptedFlagPreserved.set(Thread.currentThread().isInterrupted());
            }
        });

        worker.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        Thread.sleep(30);
        worker.interrupt();
        worker.join(2000);

        assertFalse(worker.isAlive(), "Worker thread should exit upon interruption");
        assertNotNull(thrown.get());
        assertTrue(interruptedFlagPreserved.get(), "Interrupted flag should be preserved");
    }

    @Test
    @DisplayName("Unit: Failure scenario - Non-existent product releases lock and throws ProductNotFoundException")
    void nonExistentProduct_throwsNotFoundAndReleasesLock() {
        when(mockCacheService.getProduct(999L)).thenReturn(null);
        when(mockCacheService.acquireLock(999L)).thenReturn("token-missing");
        when(productRepository.findById(999L)).thenReturn(Optional.empty());

        assertThrows(ProductNotFoundException.class, () -> productService.getProductById(999L));
        verify(mockCacheService).releaseLock(999L, "token-missing");
    }

    @Test
    @DisplayName("Unit: updateProduct saves to DB BEFORE publishing ProductChangedEvent")
    void updateProduct_savesBeforeInvalidatingCache() {
        Product existing = sampleProduct(1L, "Old");
        when(productRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        ProductDetailsDto dto = new ProductDetailsDto();
        dto.setName("New");
        dto.setPrice(200L);
        dto.setStock(5L);

        productService.updateProduct(1L, dto);

        InOrder inOrder = inOrder(productRepository, eventPublisher);
        inOrder.verify(productRepository).save(any(Product.class));
        inOrder.verify(eventPublisher).publishEvent(new ProductChangedEvent(1L));
    }

    @Test
    @DisplayName("Unit: deleteProduct deletes from DB BEFORE publishing ProductChangedEvent")
    void deleteProduct_invalidatesCache() {
        Product existing = sampleProduct(1L, "ToDelete");
        when(productRepository.findById(1L)).thenReturn(Optional.of(existing));

        productService.deleteProduct(1L);

        InOrder inOrder = inOrder(productRepository, eventPublisher);
        inOrder.verify(productRepository).delete(existing);
        inOrder.verify(eventPublisher).publishEvent(new ProductChangedEvent(1L));
    }
}
