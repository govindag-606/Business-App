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
    void straightLine_365days_tenPercent() {
        // ₹100,000 depreciated at 10%/yr for exactly 365 days → ₹90,000 remaining.
        // Pick a non-leap-year acquisition so Jan 1 → Jan 1 next year is exactly 365 days.
        def asset = a(acquiredOn: LocalDate.of(2023, 1, 1), cost: 100000.0G, rate: 10.0G)
        BigDecimal v365 = asset.valueAt(LocalDate.of(2024, 1, 1))
        assertEquals(90000.00G, v365.setScale(2))
    }

    @Test
    void flooredAtZero_whenFullyDepreciated() {
        // 100% rate for 2 years → asset dead
        def asset = a(acquiredOn: LocalDate.of(2022, 1, 1), cost: 50000.0G, rate: 100.0G)
        assertEquals(0.0G, asset.valueAt(LocalDate.of(2024, 1, 2)))
    }
}
