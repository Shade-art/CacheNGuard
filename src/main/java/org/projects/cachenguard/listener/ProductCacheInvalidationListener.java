package org.projects.cachenguard.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.projects.cachenguard.event.ProductChangedEvent;
import org.projects.cachenguard.service.redis.ProductCacheService;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProductCacheInvalidationListener {

    private final ProductCacheService productCacheService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleProductChanged(ProductChangedEvent event) {
        try {
            productCacheService.deleteProduct(event.productId());
        } catch (DataAccessException ex) {
            log.warn("Failed to invalidate Redis cache for product {} after commit", event.productId(), ex);
        }
    }
}
