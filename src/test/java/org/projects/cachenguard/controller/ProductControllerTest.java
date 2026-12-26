package org.projects.cachenguard.controller;

import org.junit.jupiter.api.Test;
import org.projects.cachenguard.DTO.ProductDetailsDto;
import org.projects.cachenguard.entity.Product;
import org.projects.cachenguard.exception.GlobalExceptionHandler;
import org.projects.cachenguard.exception.ProductNotFoundException;
import org.projects.cachenguard.service.ProductService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ProductController.class)
@Import(GlobalExceptionHandler.class)
class ProductControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ProductService productService;

    @Test
    void updateProduct_returnsUpdatedProduct() throws Exception {
        Product updated = new Product();
        updated.setId(1L);
        updated.setName("Mechanical Keyboard");
        updated.setPrice(150L);
        updated.setStock(20L);

        when(productService.updateProduct(eq(1L), any(ProductDetailsDto.class))).thenReturn(updated);

        mockMvc.perform(put("/api/products/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Mechanical Keyboard",
                                  "price": 150,
                                  "stock": 20
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.name").value("Mechanical Keyboard"))
                .andExpect(jsonPath("$.price").value(150))
                .andExpect(jsonPath("$.stock").value(20));
    }

    @Test
    void updateProduct_returnsNotFound_whenMissing() throws Exception {
        when(productService.updateProduct(eq(42L), any(ProductDetailsDto.class)))
                .thenThrow(new ProductNotFoundException(42L));

        mockMvc.perform(put("/api/products/42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Keyboard",
                                  "price": 150,
                                  "stock": 20
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Product not found with id42"));
    }

    @Test
    void updateProduct_returnsBadRequest_whenRequiredFieldMissing() throws Exception {
        mockMvc.perform(put("/api/products/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Keyboard"
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(productService, never()).updateProduct(any(), any());
    }

    @Test
    void deleteProduct_returnsNoContent_whenDeleted() throws Exception {
        doNothing().when(productService).deleteProduct(1L);

        mockMvc.perform(delete("/api/products/1"))
                .andExpect(status().isNoContent());

        verify(productService).deleteProduct(1L);
    }

    @Test
    void deleteProduct_returnsNotFound_whenMissing() throws Exception {
        doThrow(new ProductNotFoundException(42L)).when(productService).deleteProduct(42L);

        mockMvc.perform(delete("/api/products/42"))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Product not found with id42"));
    }
}
