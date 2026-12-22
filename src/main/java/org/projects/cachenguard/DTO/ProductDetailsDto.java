package org.projects.cachenguard.DTO;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ProductDetailsDto {

    @NotNull
    private String name;

    @NotNull
    private Long price;

    @NotNull
    private Long stock;

}
