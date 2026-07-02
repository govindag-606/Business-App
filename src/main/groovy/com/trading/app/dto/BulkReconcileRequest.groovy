package com.trading.app.dto

import jakarta.validation.constraints.*

/**
 * Request DTO for bulk reconciliation endpoint.
 * Enforces input size constraints to prevent DOS attacks and includes
 * idempotency key for safe retry handling.
 */
class BulkReconcileRequest {
    @NotNull(message = "transferIds are required")
    @Size(min = 1, max = 100, message = "transferIds must contain 1-100 items")
    List<Long> transferIds

    @NotNull(message = "idempotencyKey is required")
    @Pattern(regexp = '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
            message = "idempotencyKey must be a valid UUID")
    String idempotencyKey
}
