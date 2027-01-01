package com.trading.app.repository

import com.trading.app.entity.ledger.InvoiceLineItem
import com.trading.app.entity.ledger.TransactionType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface InvoiceLineItemRepository extends JpaRepository<InvoiceLineItem, Long> {
    // Tenant-scoped via @TenantId on entity

    @Query("SELECT li FROM InvoiceLineItem li WHERE li.product.id = :productId AND li.transaction.type = :type")
    List<InvoiceLineItem> findByProductIdAndTransactionType(@Param("productId") Long productId, @Param("type") TransactionType type)
}
