package com.trading.app.repository

import com.trading.app.entity.ledger.InvoiceLineItem
import org.springframework.data.jpa.repository.JpaRepository

interface InvoiceLineItemRepository extends JpaRepository<InvoiceLineItem, Long> {
    // Tenant-scoped via @TenantId on entity
}
