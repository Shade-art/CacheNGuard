package org.projects.cachenguard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.ProductService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(properties = "spring.data.redis.port=6399")
class RedisUnavailableIntegrationTest {

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductService productService;

    @Test
    @DisplayName("Task 7a: Real Redis unavailable - getProductById falls back to PostgreSQL instead of failing")
    void redisUnavailable_integration() {
        Product p = new Product();
        p.setName("Redis Down Fallback");
        p.setPrice(120L);
        p.setStock(4L);
        Product saved = productRepository.save(p);

        try {
            Product result = productService.getProductById(saved.getId());
            assertEquals("Redis Down Fallback", result.getName());
        } finally {
            productRepository.deleteById(saved.getId());
        }
    }
}
