package com.trading.app.repository

import com.trading.app.entity.ledger.CreditDebitNote
import com.trading.app.entity.ledger.NoteType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface CreditDebitNoteRepository extends JpaRepository<CreditDebitNote, Long> {
    List<CreditDebitNote> findAllByOrderByNoteDateDescIdDesc()
    List<CreditDebitNote> findByNoteTypeOrderByNoteDateDescIdDesc(NoteType type)
    List<CreditDebitNote> findByOriginalTransactionId(Long originalTransactionId)
}
