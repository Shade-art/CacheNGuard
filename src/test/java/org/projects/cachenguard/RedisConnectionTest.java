package org.projects.cachenguard;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DataRedisTest
class RedisConnectionTest {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    void shouldConnectToRedis() {

        redisTemplate.opsForValue()
                .set("test:key", "Hello Redis");

        String value = redisTemplate.opsForValue()
                .get("test:key");

        assertEquals("Hello Redis", value);
    }
}