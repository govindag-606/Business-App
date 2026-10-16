package com.trading.app.entity

import org.junit.jupiter.api.Test
import java.time.LocalDate
import static org.junit.jupiter.api.Assertions.*

class AssetValueAtTest {

    private static Asset a(Map m) {
        new Asset(
            name: m.name ?: "x",
            acquiredOn: m.acquiredOn,
            cost: m.cost,
            depreciationRatePercent: m.rate,
            disposedOn: m.disposedOn
        )
    }

    @Test
    void nullRate_holdsCost() {
        def asset = a(acquiredOn: LocalDate.of(2020, 1, 1), cost: 100000.0G, rate: null)
        assertEquals(100000.0G, asset.valueAt(LocalDate.of(2025, 1, 1)))
    }

    @Test
    void beforeAcquisition_isZero() {
        def asset = a(acquiredOn: LocalDate.of(2024, 1, 1), cost: 50000.0G, rate: 10.0G)
        assertEquals(0.0G, asset.valueAt(LocalDate.of(2023, 12, 31)))
    }

    @Test
    void disposedBefore_isZero() {
        def asset = a(acquiredOn: LocalDate.of(2020, 1, 1), cost: 100000.0G, rate: 10.0G,
                      disposedOn: LocalDate.of(2024, 1, 1))
        assertEquals(0.0G, asset.valueAt(LocalDate.of(2025, 6, 1)))
    }

    @Test
    void straightLine_fourYears_tenPercent() {
        // 365.25-day year absorbs leap drift. Over 4 calendar years incl. 1 leap:
        //   Jan 1 2020 → Jan 1 2024 = 1461 days = 1461/365.25 = 4.0 years exactly
        //   depreciation = 100000 × 10 × 4 / 100 = 40000 → remaining 60000.
        def asset = a(acquiredOn: LocalDate.of(2020, 1, 1), cost: 100000.0G, rate: 10.0G)
        BigDecimal v4y = asset.valueAt(LocalDate.of(2024, 1, 1))
        assertEquals(60000.00G, v4y.setScale(2))
    }

    @Test
    void flooredAtZero_whenFullyDepreciated() {
        // 100% rate for 2 years → asset dead
        def asset = a(acquiredOn: LocalDate.of(2022, 1, 1), cost: 50000.0G, rate: 100.0G)
        assertEquals(0.0G, asset.valueAt(LocalDate.of(2024, 1, 2)))
    }
}
