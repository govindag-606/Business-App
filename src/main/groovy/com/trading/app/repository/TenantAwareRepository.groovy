package com.trading.app.repository

import jakarta.persistence.EntityManager
import org.hibernate.Session
import org.springframework.data.jpa.repository.support.JpaEntityInformation
import org.springframework.data.jpa.repository.support.SimpleJpaRepository

// Base class of every repository. Load by id (em.find) does not get the @TenantId filter,
// so another firm's row is treated as not found. deleteById goes through findById too.
class TenantAwareRepository<T, ID> extends SimpleJpaRepository<T, ID> {

    private final EntityManager entityManager

    TenantAwareRepository(JpaEntityInformation<T, ?> entityInformation, EntityManager entityManager) {
        super(entityInformation, entityManager)
        this.entityManager = entityManager
    }

    @Override
    Optional<T> findById(ID id) {
        Optional<T> found = super.findById(id)
        if (!found.present || !found.get().hasProperty('ownerUserId')) return found
        // The session's tenant, i.e. the value its query filter uses.
        Object tenant = entityManager.unwrap(Session).tenantIdentifierValue
        return found.get().ownerUserId == tenant ? found : Optional.<T> empty()
    }
}
