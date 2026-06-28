package com.trading.app.entity

enum ReconciliationStatus {
    PENDING("Pending", "warning"),
    MATCHED("Matched", "success"),
    UNMATCHED("Unmatched", "danger"),
    AMBIGUOUS("Ambiguous", "secondary"),
    MANUAL_OVERRIDE("Overridden", "info")

    String label
    String badgeColor

    ReconciliationStatus(String label, String badgeColor) {
        this.label = label
        this.badgeColor = badgeColor
    }
}
