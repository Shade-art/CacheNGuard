package org.projects.cachenguard.repository;

import org.projects.cachenguard.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductRepository extends JpaRepository<Product,Long> {

}
