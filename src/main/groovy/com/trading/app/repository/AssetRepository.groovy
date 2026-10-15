package com.trading.app.repository

import com.trading.app.entity.Asset
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface AssetRepository extends JpaRepository<Asset, Long> {
    List<Asset> findAllByOrderByAcquiredOnDesc()
}
