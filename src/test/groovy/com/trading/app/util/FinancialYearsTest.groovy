package com.trading.app.util

import org.junit.jupiter.api.Test

import java.time.LocalDate

import static org.junit.jupiter.api.Assertions.assertEquals

class FinancialYearsTest {

    @Test
    void yearRunsFirstAprilToThirtyFirstMarch() {
        assertEquals(LocalDate.of(2024, 4, 1), FinancialYears.startOf(LocalDate.of(2025, 3, 31)))
        assertEquals(LocalDate.of(2025, 4, 1), FinancialYears.startOf(LocalDate.of(2025, 4, 1)))
        assertEquals(LocalDate.of(2025, 4, 1), FinancialYears.startOf(LocalDate.of(2025, 12, 31)))
    }

    @Test
    void labelsByStartYear() {
        assertEquals("2024-25", FinancialYears.labelOf(LocalDate.of(2025, 3, 31)))
        assertEquals("2025-26", FinancialYears.labelOf(LocalDate.of(2025, 4, 1)))
        assertEquals("2099-00", FinancialYears.labelOf(LocalDate.of(2099, 4, 1)))
    }

    @Test
    void labelToDates() {
        assertEquals(LocalDate.of(2024, 4, 1), FinancialYears.startOf("2024-25"))
        assertEquals(LocalDate.of(2025, 3, 31), FinancialYears.endOf("2024-25"))
        assertEquals(LocalDate.of(2028, 3, 31), FinancialYears.endOf("2027-28"))
    }
}
