package org.projects.cachenguard.service.redis;

import org.projects.cachenguard.entity.Product;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class ProductCacheService {

    private static final Duration PRODUCT_CACHE_TTL = Duration.ofMinutes(10);
    private static final Duration NEGATIVE_CACHE_TTL = Duration.ofSeconds(60);
    private static final Duration LOCK_TTL = Duration.ofSeconds(5);
    private static final String NEGATIVE_CACHE_MARKER = "__NULL__";

    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT =
            new DefaultRedisScript<>(
                    "if redis.call('get', KEYS[1]) == ARGV[1] " +
                            "then return redis.call('del', KEYS[1]) " +
                            "else return 0 end",
                    Long.class
            );

    private static final DefaultRedisScript<Long> EXTEND_LOCK_SCRIPT =
            new DefaultRedisScript<>(
                    "if redis.call('get', KEYS[1]) == ARGV[1] " +
                            "then return redis.call('pexpire', KEYS[1], ARGV[2]) " +
                            "else return 0 end",
                    Long.class
            );

    public final StringRedisTemplate redisTemplate;
    public final ObjectMapper objectMapper;

    ProductCacheService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
    }

    public String getProductKey(Long id) {
        return "product:" + id;
    }

    public String getLockKey(Long id) {
        return "lock:product:" + id;
    }

    public Product getProduct(Long id) {
        String json = redisTemplate.opsForValue().get(getProductKey(id));
        if (json == null || NEGATIVE_CACHE_MARKER.equals(json)) {
            return null;
        }
        return objectMapper.readValue(json, Product.class);
    }

    public boolean isProductMarkedMissing(Long id) {
        String cached = redisTemplate.opsForValue().get(getProductKey(id));
        return NEGATIVE_CACHE_MARKER.equals(cached);
    }

    public void cacheProduct(Product product) {
        String json = objectMapper.writeValueAsString(product);
        redisTemplate.opsForValue().set(getProductKey(product.getId()), json, PRODUCT_CACHE_TTL);
    }

    public void cacheMissingProduct(Long id) {
        redisTemplate.opsForValue().set(getProductKey(id), NEGATIVE_CACHE_MARKER, NEGATIVE_CACHE_TTL);
    }

    public void deleteProduct(Long id) {
        redisTemplate.delete(getProductKey(id));
    }

    public String acquireLock(Long id) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(getLockKey(id), token, LOCK_TTL);
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    public boolean extendLock(Long id, String token, Duration ttl) {
        Long extended = redisTemplate.execute(
                EXTEND_LOCK_SCRIPT,
                List.of(getLockKey(id)),
                token,
                String.valueOf(ttl.toMillis())
        );
        return Long.valueOf(1L).equals(extended);
    }

    public void releaseLock(Long id, String token) {
        redisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(getLockKey(id)), token);
    }
}
