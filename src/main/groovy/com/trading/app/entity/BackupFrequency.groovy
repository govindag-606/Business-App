package com.trading.app.entity

import java.time.Duration

enum BackupFrequency {
    NONE   (null),
    DAILY  (Duration.ofDays(1)),
    WEEKLY (Duration.ofDays(7)),
    MONTHLY(Duration.ofDays(30))   // ponytail: 30-day approximation. Calendar-month precision adds calendar code for no real benefit on a backup cadence.

    final Duration interval
    BackupFrequency(Duration interval) { this.interval = interval }
}
