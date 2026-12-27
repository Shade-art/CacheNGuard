package org.projects.cachenguard.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.repository.ProductRepository;
import org.projects.cachenguard.service.redis.ProductCacheService;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private ProductCacheService productCacheService;

    @InjectMocks
    private ProductService productService;

    @Test
    void updateProduct_updatesFieldsAndSaves_whenProductExists() {
        Product existing = new Product();
        existing.setId(1L);
        existing.setName("Old Name");
        existing.setPrice(100L);
        existing.setStock(5L);

        ProductDetailsDto dto = new ProductDetailsDto();
        dto.setName("New Name");
        dto.setPrice(250L);
        dto.setStock(12L);

        when(productRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Product updated = productService.updateProduct(1L, dto);

        assertEquals(1L, updated.getId());
        assertEquals("New Name", updated.getName());
        assertEquals(250L, updated.getPrice());
        assertEquals(12L, updated.getStock());
        verify(productCacheService).deleteProduct(1L);
        verify(productRepository).save(existing);
    }

    @Test
    void updateProduct_deletesCachedProductBeforeSaving_whenProductIsCached() {
        Product cached = new Product();
        cached.setId(1L);
        cached.setName("Cached Name");
        cached.setPrice(100L);
        cached.setStock(5L);

        ProductDetailsDto dto = new ProductDetailsDto();
        dto.setName("Updated Name");
        dto.setPrice(250L);
        dto.setStock(12L);

        when(productCacheService.getProduct(1L)).thenReturn(cached);
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Product updated = productService.updateProduct(1L, dto);

        assertEquals(1L, updated.getId());
        assertEquals("Updated Name", updated.getName());
        assertEquals(250L, updated.getPrice());
        assertEquals(12L, updated.getStock());

        verify(productCacheService).getProduct(1L);
        verify(productRepository, never()).findById(any());
        verify(productCacheService, never()).cacheProduct(any());

        InOrder inOrder = inOrder(productCacheService, productRepository);
        inOrder.verify(productCacheService).deleteProduct(1L);
        inOrder.verify(productRepository).save(cached);
    }

    @Test
    void updateProduct_throwsProductNotFound_whenMissing() {
        ProductDetailsDto dto = new ProductDetailsDto();
        dto.setName("New Name");
        dto.setPrice(250L);
        dto.setStock(12L);

        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ProductNotFoundException.class, () -> productService.updateProduct(99L, dto));
        verify(productCacheService, never()).deleteProduct(any());
        verify(productRepository, never()).save(any());
    }

    @Test
    void deleteProduct_deletesExistingProduct_whenProductExists() {
        Product existing = new Product();
        existing.setId(1L);

        when(productRepository.findById(1L)).thenReturn(Optional.of(existing));

        productService.deleteProduct(1L);

        verify(productRepository).delete(existing);
    }

    @Test
    void deleteProduct_throwsProductNotFound_whenMissing() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ProductNotFoundException.class, () -> productService.deleteProduct(99L));
        verify(productRepository, never()).delete(any());
    }
}
