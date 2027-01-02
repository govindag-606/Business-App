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

    /** An imported bill with several products is saved as one row per product, and only the first row holds its PDF.
     *  A bill entered again after the first was cancelled is another paper. */
    static final String SAME_BILL = "s.party = b.party and s.type = b.type and lower(s.invoiceNumber) = lower(b.invoiceNumber) and s.invoiceNumber <> '' " +
        "and s.financialYear = b.financialYear and s.customerName = b.customerName " +
        "and (b.cancelledAt is null or s.dateCreated < b.cancelledAt) and (s.cancelledAt is null or b.dateCreated < s.cancelledAt)"

    @Query("select d from Document d join d.transaction b, Transaction s where d.kind = com.trading.app.entity.DocumentKind.PRIMARY_BILL and s.id = :id and " + SAME_BILL +
        " order by case when b.cancelledAt is null then 0 else 1 end, d.id desc")
    List<Document> findBillsOfSameNumber(Long id)

    @Query("select distinct s.id from Document d join d.transaction b, Transaction s where d.kind = com.trading.app.entity.DocumentKind.PRIMARY_BILL and " + SAME_BILL)
    List<Long> findTxnIdsSharingABill()
}
