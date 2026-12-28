package org.projects.cachenguard.service.redis;



//Redis read, write and delete operations

import org.projects.cachenguard.entity.Product;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.List;

@Service
public class ProductCacheService {
    public final StringRedisTemplate redisTemplate;
    public final ObjectMapper objectMapper;

    ProductCacheService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper)
    {
        this.objectMapper=objectMapper;
        this.redisTemplate=redisTemplate;
    }

    public Product getProduct(Long id)
    {
        //get key
        String key = "product:"+id;

        //get (value as string)
        String json = redisTemplate.opsForValue().get(key);

        //check if its null
        if(json==null)
        {
            return null;
        }

        //convert json to product to return using mapper
       return objectMapper.readValue(json,Product.class);
    }

    public void cacheProduct(Product product)
    {
        String key = "product:"+product.getId();
        String json = objectMapper.writeValueAsString(product);

        redisTemplate.opsForValue().set(key,json, Duration.ofSeconds(2000));

    }

    public void deleteProduct(Long id)
    {
        String key = "product:"+id;
        redisTemplate.delete(key);
    }

    public String getLockKey (Long id)
    {
        return "lock:product:"+id;
    }
    public String acquireLock(Long id)
    {
        // SET lock:product:101 <token> NX PX 5000
        String lockKey = getLockKey(id);
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey,token,5, TimeUnit.SECONDS);
        if(acquired)
        {
            return token;
        }
        else
            return null;
    }

    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT =
            new DefaultRedisScript<>(
                    "if redis.call('get', KEYS[1]) == ARGV[1] " +
                            "then return redis.call('del', KEYS[1]) " +
                            "else return 0 end",
                    Long.class
            );

    public void releaseLock(Long id, String token) {

        String lockKey = getLockKey(id);
        redisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), token);
    }
}
