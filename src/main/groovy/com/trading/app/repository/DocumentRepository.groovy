package com.trading.app.repository

import com.trading.app.entity.Document
import com.trading.app.entity.DocumentKind
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface DocumentRepository extends JpaRepository<Document, Long> {
    List<Document> findByPartyId(Long partyId)
    List<Document> findByTransactionId(Long transactionId)
    void deleteByPartyId(Long partyId)
    void deleteByTransactionId(Long transactionId)

    List<Document> findByTransactionIdAndKind(Long transactionId, DocumentKind kind)

    /** Batch lookup for the transactions list: which txn IDs have a primary bill attached. */
    @Query("select d.transaction.id from Document d where d.kind = com.trading.app.entity.DocumentKind.PRIMARY_BILL and d.transaction.id in :ids")
    List<Long> findTxnIdsWithPrimaryBill(List<Long> ids)
}
