package org.projects.cachenguard.service.redis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.projects.cachenguard.entity.Product;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductCacheServiceUnitTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private Product sampleProduct(Long id, String name) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setPrice(100L);
        p.setStock(10L);
        return p;
    }

    @Test
    @DisplayName("Unit: Cache TTL should be 10 minutes (600s) per specification")
    void cacheProduct_usesTenMinuteTtl() {
        ProductCacheService cacheService = new ProductCacheService(redisTemplate, new ObjectMapper());
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Product p = sampleProduct(7L, "TTL Product");
        cacheService.cacheProduct(p);

        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(valueOperations).set(eq("product:7"), anyString(), ttlCaptor.capture());
        assertEquals(Duration.ofMinutes(10), ttlCaptor.getValue(),
                "Expected 10-minute (600s) TTL per specification, but got " + ttlCaptor.getValue());
    }

    @Test
    @DisplayName("Unit: acquireLock and releaseLock must target the exact same Redis lock key")
    void lockKeys_acquireAndReleaseMatch() {
        ProductCacheService cacheService = new ProductCacheService(redisTemplate, new ObjectMapper());
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), eq(Duration.ofSeconds(5))))
                .thenReturn(Boolean.TRUE);

        String token = cacheService.acquireLock(42L);
        assertNotNull(token);

        ArgumentCaptor<String> acquireKeyCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).setIfAbsent(acquireKeyCaptor.capture(), eq(token), eq(Duration.ofSeconds(5)));

        cacheService.releaseLock(42L, token);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> releaseKeysCaptor = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate).execute(any(RedisScript.class), releaseKeysCaptor.capture(), eq(token));

        assertEquals(List.of(acquireKeyCaptor.getValue()), releaseKeysCaptor.getValue(),
                "acquireLock key and releaseLock key do not match!");
    }

    @Test
    @DisplayName("Unit: acquireLock handles null Boolean return from setIfAbsent without NPE")
    void acquireLock_nullReturnDoesNotThrowNpe() {
        ProductCacheService cacheService = new ProductCacheService(redisTemplate, new ObjectMapper());
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), eq(Duration.ofSeconds(5))))
                .thenReturn(null);

        assertDoesNotThrow(() -> {
            String token = cacheService.acquireLock(10L);
            assertNull(token);
        });
    }
}
