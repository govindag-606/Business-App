package com.trading.app.dto

import jakarta.validation.constraints.*

/**
 * Request DTO for bulk reconciliation endpoint.
 * Caps transferIds at 100 to bound per-request work.
 */
class BulkReconcileRequest {
    @NotNull(message = "transferIds are required")
    @Size(min = 1, max = 100, message = "transferIds must contain 1-100 items")
    List<Long> transferIds
}
