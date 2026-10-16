package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.Asset
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AssetRepository
import com.trading.app.security.TenantContext
import jakarta.validation.Validator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class AssetService {

    @PackageScope final AssetRepository assetRepository
    @PackageScope final Validator validator

    AssetService(AssetRepository assetRepository, Validator validator) {
        this.assetRepository = assetRepository
        this.validator = validator
    }

    List<Asset> getAll() {
        assetRepository.findAllByOrderByAcquiredOnDesc()
    }

    Asset getById(Long id) {
        assetRepository.findById(id).orElseThrow {
            new ValidationException("Asset not found: $id")
        }
    }

    Asset create(Asset asset) {
        Long userId = TenantContext.getUserId()
        if (userId == null || userId == -1L) throw new IllegalStateException("No tenant context")
        asset.ownerUserId = userId
        validate(asset)
        assetRepository.save(asset)
    }

    Asset update(Long id, Asset details) {
        def asset = getById(id)
        asset.name = details.name
        asset.acquiredOn = details.acquiredOn
        asset.cost = details.cost
        asset.depreciationRatePercent = details.depreciationRatePercent
        asset.disposedOn = details.disposedOn
        asset.description = details.description
        asset.lastUpdated = new Date()
        validate(asset)
        assetRepository.save(asset)
    }

    void delete(Long id) {
        // Load through getById so a bad id surfaces a ValidationException ("Asset not found: $id")
        // instead of a 500 from EmptyResultDataAccessException. Also honors tenant isolation.
        def asset = getById(id)
        assetRepository.delete(asset)
    }

    // Total book value of all held assets as of today, used by Balance Sheet
    BigDecimal totalBookValue(LocalDate asOf = LocalDate.now()) {
        getAll().sum { it.valueAt(asOf) } ?: 0.0G
    }

    private void validate(Asset asset) {
        if (asset.disposedOn != null && asset.acquiredOn != null && asset.disposedOn.isBefore(asset.acquiredOn)) {
            throw new ValidationException("Disposal date cannot be before acquisition date.")
        }
        def violations = validator.validate(asset)
        if (!violations.isEmpty()) {
            throw new ValidationException(violations.collect { "${it.propertyPath}: ${it.message}" }.join("; "))
        }
    }
}
