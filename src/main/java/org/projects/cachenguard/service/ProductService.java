package org.projects.cachenguard.service;

import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ProductService {
    ProductRepository productRepository;
    ProductService(ProductRepository productRepository)
    {
        this.productRepository = productRepository;
    }
    public Product getProductById(Long id)
    {
        return productRepository.findById(id).orElseThrow(()->
                new ProductNotFoundException(id));
    }

    public List<Product> getAllProducts()
    {
        return productRepository.findAll();
    }
}
