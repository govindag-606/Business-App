package com.trading.app.util

import java.time.LocalDate

class AppConstants {
    // Date/Time
    static final LocalDate DATA_EPOCH = LocalDate.of(2020, 1, 1)
    static final int END_OF_DAY_HOUR = 23
    static final int END_OF_DAY_MINUTE = 59
    static final int END_OF_DAY_SECOND = 59

    // Number formatting
    static final int DECIMAL_SCALE = 2
    static final int CALCULATION_SCALE = 6
    static final BigDecimal HUNDRED = 100G
    static final BigDecimal ZERO = 0.0G

    // Date ranges (days)
    static final int HISTORY_DAYS_30 = 30
    static final int HISTORY_DAYS_90 = 90
}
