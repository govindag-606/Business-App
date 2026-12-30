package com.trading.app.repository

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityNotFoundException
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

    // F1b (owner-approved 2026-12-30): getReferenceById returns a lazy proxy via
    // em.getReference(), bypassing both the @TenantId filter and our findById guard.
    // A detached-entity save that was handed one of those proxies could then reach
    // across firms. Route it through findById so the tenant check applies; throw
    // EntityNotFoundException (the same exception JPA raises on an invalid reference)
    // when the row either does not exist or belongs to another tenant.
    @Override
    T getReferenceById(ID id) {
        return findById(id).orElseThrow { new EntityNotFoundException(
            "Entity with id ${id} not found or not accessible in this tenant") }
    }

    // Spring Data still ships the deprecated getOne/getById aliases; both delegate
    // to em.getReference() by default. Shadow them so no caller can slip past the
    // tenant check by picking the older name.
    @Override
    @Deprecated
    T getOne(ID id) {
        return getReferenceById(id)
    }

    @Override
    @Deprecated
    T getById(ID id) {
        return getReferenceById(id)
    }
}
