package org.projects.cachenguard.listener;

import lombok.RequiredArgsConstructor;
import org.projects.cachenguard.event.ProductChangedEvent;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class ProductCacheInvalidationListener {

    private final ProductCacheService productCacheService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleProductChanged(ProductChangedEvent event) {

        productCacheService.deleteProduct(event.productId());
    }
}