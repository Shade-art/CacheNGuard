package org.projects.cachenguard.controller;

import jakarta.validation.Valid;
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
    public ResponseEntity<Product> addProduct(@Valid @RequestBody ProductDetailsDto productDetailsDto){
        Product savedProduct = productService.addProduct(productDetailsDto);
        return ResponseEntity
                .status(HttpStatus.OK)
                .body(savedProduct);
    }

    @PostMapping("/bulk")
    public ResponseEntity<List<Product>> createProducts(@Valid @RequestBody List<ProductDetailsDto> productsDTO)
    {
        List<Product> products = productService.createProducts(productsDTO);
            return ResponseEntity
                    .status(HttpStatus.OK)
                    .body(products);
    }

    @PutMapping("/{id}")
    public ResponseEntity<Product> updateProduct(
            @PathVariable Long id,
            @Valid @RequestBody ProductDetailsDto productDetailsDto)
    {
        Product updatedProduct = productService.updateProduct(id, productDetailsDto);
        return ResponseEntity.ok(updatedProduct);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteProduct(@PathVariable Long id)
    {
        productService.deleteProduct(id);
        return ResponseEntity.noContent().build();
    }
}
