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

    public Product getProductById(Long id)
    {
        Product product = productCacheService.getProduct(id);
        if(product == null)
        {
            product = productRepository.findById(id).orElseThrow(
                    ()-> new ProductNotFoundException(id)
            );

            productCacheService.cacheProduct(product);
            return product;
        }
        else
        {
            return product;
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
