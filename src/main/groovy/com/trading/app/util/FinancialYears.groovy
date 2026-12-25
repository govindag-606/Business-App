package com.trading.app.util

import java.time.LocalDate

// The one place for financial-year date maths. Indian income tax and GST both run
// the year 1 April – 31 March, so the start is fixed, not a firm setting.
final class FinancialYears {

    private FinancialYears() {}

    /** First day (1 April) of the FY that contains date. */
    static LocalDate startOf(LocalDate date) {
        LocalDate start = LocalDate.of(date.year, 4, 1)
        return date.isBefore(start) ? start.minusYears(1) : start
    }

    /** Label of the FY that contains date, e.g. 2025-03-31 → "2024-25". */
    static String labelOf(LocalDate date) {
        int startYear = startOf(date).year
        return "${startYear}-${String.format('%02d', (startYear + 1) % 100)}"
    }

    /** First day of the FY with this label ("2024-25" → 2024-04-01). The label must already be validated. */
    static LocalDate startOf(String label) {
        return LocalDate.of(Integer.parseInt(label.split('-')[0]), 4, 1)
    }

    /** Last day of the FY with this label ("2024-25" → 2025-03-31). */
    static LocalDate endOf(String label) {
        return startOf(label).plusYears(1).minusDays(1)
    }
}
