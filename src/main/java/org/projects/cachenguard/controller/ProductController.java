package org.projects.cachenguard.controller;

import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.service.ProductService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/products")
public class ProductController {
    ProductService productService;
    ProductController(ProductService productService)
    {
        this.productService = productService;
    }

    @GetMapping
    public ResponseEntity<List<Product>> getAllProducts() {
        List<Product> products = productService.getAllProducts();
        return ResponseEntity.ok(products);
    }

    @GetMapping("/{id}")
    public Product getProductById(@PathVariable Long id){
        return productService.getProductById(id);
    }

    @PostMapping
    public ResponseEntity<Product> addProduct(@RequestBody ProductDetailsDto productDetailsDto){
        Product savedProduct = productService.addProduct(productDetailsDto);
        return ResponseEntity
                .status(HttpStatus.OK)
                .body(savedProduct);
    }

    @PostMapping("/bulk")
    public ResponseEntity<List<Product>> createProducts(@RequestBody List<ProductDetailsDto> productsDTO)
    {
        List<Product> products = productService.createProducts(productsDTO);
            return ResponseEntity
                    .status(HttpStatus.OK)
                    .body(products);
    }
}
