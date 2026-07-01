package com.trading.app.repository

import com.trading.app.entity.Document
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface DocumentRepository extends JpaRepository<Document, Long> {
    List<Document> findByPartyId(Long partyId)
    List<Document> findByTransactionId(Long transactionId)
    void deleteByPartyId(Long partyId)
    void deleteByTransactionId(Long transactionId)
}
