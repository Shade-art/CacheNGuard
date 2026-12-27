package org.projects.cachenguard.service.redis;



//Redis read, write and delete operations

import org.projects.cachenguard.entity.Product;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;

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

        redisTemplate.opsForValue().set(key,json, Duration.ofSeconds(20));

    }

    public void deleteProduct(Long id)
    {
        String key = "product:"+id;
        redisTemplate.delete(key);
    }

}
