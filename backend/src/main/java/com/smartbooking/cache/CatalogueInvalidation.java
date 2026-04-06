package com.smartbooking.cache;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.resources.ResourceService.ResourceChanged;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Invalidates the catalogue cache only after an admin change has committed (REDIS-03). Invalidating
 * inside the transaction would let a concurrent reader cache the old row again before the commit;
 * after a rollback nothing is invalidated because nothing changed.
 */
@Component
@ApiProcess
public class CatalogueInvalidation {

    private final CatalogueCache cache;

    public CatalogueInvalidation(CatalogueCache cache) {
        this.cache = cache;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(ResourceChanged event) {
        cache.invalidate(event.resourceId());
    }
}
