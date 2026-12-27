package org.projects.cachenguard.service;

import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class ProductService {
    ProductRepository productRepository;
    ProductCacheService productCacheService;
    ProductService(ProductRepository productRepository,ProductCacheService productCacheService)
    {
        this.productRepository = productRepository;
        this.productCacheService = productCacheService;
    }

    public Product getProductById(Long id) {

        // 1. Check Redis first
        Product product = productCacheService.getProduct(id);

        if (product != null) {
            return product;
        }

        // 2. Try acquiring the lock
        String token = productCacheService.acquireLock(id);

        if (token == null) {
            // Another request is fetching this product
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }

            // Retry: cache might now contain the product
            return getProductById(id);
        }

        try {
            // 3. Double-check Redis after acquiring the lock
            product = productCacheService.getProduct(id);

            if (product != null) {
                return product;
            }

            // 4. Fetch from PostgreSQL
            product = productRepository.findById(id)
                    .orElseThrow(() -> new ProductNotFoundException(id));

            // 5. Store in Redis
            productCacheService.cacheProduct(product);

            return product;

        } finally {
            // 6. Release our lock using the Lua script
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

    public Product updateProduct(Long id, ProductDetailsDto productDetails)
    {
        Product existingProduct = getProductById(id);
        applyProductDetails(existingProduct, productDetails);
        productCacheService.deleteProduct(id);
        return productRepository.save(existingProduct);
    }

    public void deleteProduct(Long id)
    {
        Product existingProduct = getProductById(id);
        productRepository.delete(existingProduct);
    }

    private void applyProductDetails(Product product, ProductDetailsDto productDetails)
    {
        product.setName(productDetails.getName());
        product.setPrice(productDetails.getPrice());
        product.setStock(productDetails.getStock());
    }
}
