package org.projects.cachenguard.service;

import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.repository.ProductRepository;
import org.springframework.stereotype.Service;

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
                new RuntimeException("product not found with id="+id));
    }
}
