package org.projects.cachenguard.service;

import jakarta.transaction.Transactional;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.event.ProductChangedEvent;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;


@Service
public class ProductService {
    ProductRepository productRepository;
    ProductCacheService productCacheService;
    private final ApplicationEventPublisher eventPublisher;
    ProductService(ProductRepository productRepository,ProductCacheService productCacheService,ApplicationEventPublisher eventPublisher)
    {
        this.productRepository = productRepository;
        this.productCacheService = productCacheService;
        this.eventPublisher=eventPublisher;
    }

    public Product getProductById(Long id) {

        // 1. First cache check
        Product product = productCacheService.getProduct(id);

        if (product != null) {
            return product;
        }

        // 2. Try acquiring lock
        String token = productCacheService.acquireLock(id);

        // 3. If lock is unavailable, retry
        if (token == null) {

            for (int i = 0; i < 20; i++) {

                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Interrupted while waiting for lock", e);
                }

                // Check whether another request populated Redis
                product = productCacheService.getProduct(id);

                if (product != null) {
                    return product;
                }

                // Try acquiring the lock again
                token = productCacheService.acquireLock(id);

                if (token != null) {
                    break;
                }
            }

            if (token == null) {
                throw new RuntimeException("Could not acquire product cache lock");
            }
        }

        try {
            // 4. Double-check Redis
            product = productCacheService.getProduct(id);

            if (product != null) {
                return product;
            }

            // 5. Fetch from PostgreSQL
            product = productRepository.findById(id)
                    .orElseThrow(() -> new ProductNotFoundException(id));

            // 6. Populate Redis
            productCacheService.cacheProduct(product);

            return product;

        } finally {
            // 7. Release our lock
            productCacheService.releaseLock(id, token);
        }
    }

    public List<Product> getAllProducts()
    {
        return productRepository.findAll();
    }

    public Product addProduct(ProductDetailsDto productDetails)
    {
        Product newProduct = new Product();
        applyProductDetails(newProduct, productDetails);
        return productRepository.save(newProduct);
    }

    public List<Product> createProducts(List<ProductDetailsDto> productListDto)
    {
        List<Product> list = new ArrayList<>();
        for(ProductDetailsDto productDetails : productListDto)
        {
            Product newProduct = new Product();
            applyProductDetails(newProduct, productDetails);
            list.add(newProduct);
        }
        productRepository.saveAll(list);
        return list;

    }
    @Transactional
    public Product updateProduct(Long id, ProductDetailsDto productDetails)
    {
        Product existingProduct = productRepository.findById(id).orElseThrow(
                ()-> new ProductNotFoundException(id)
        );
        applyProductDetails(existingProduct, productDetails);
        Product updatedProduct = productRepository.save(existingProduct);

        eventPublisher.publishEvent(new ProductChangedEvent(id));

        return updatedProduct;
    }
    @Transactional
    public void deleteProduct(Long id)
    {
        Product existingProduct = productRepository.findById(id).orElseThrow(
                ()-> new ProductNotFoundException(id)
        );
        productRepository.delete(existingProduct);
        eventPublisher.publishEvent(new ProductChangedEvent(id));

    }

    private void applyProductDetails(Product product, ProductDetailsDto productDetails)
    {
        product.setName(productDetails.getName());
        product.setPrice(productDetails.getPrice());
        product.setStock(productDetails.getStock());
    }
}
