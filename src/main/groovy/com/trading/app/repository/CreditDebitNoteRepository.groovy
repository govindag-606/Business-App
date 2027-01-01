package com.trading.app.repository

import com.trading.app.entity.ledger.CreditDebitNote
import com.trading.app.entity.ledger.NoteType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface CreditDebitNoteRepository extends JpaRepository<CreditDebitNote, Long> {
    List<CreditDebitNote> findAllByOrderByNoteDateDescIdDesc()
    List<CreditDebitNote> findByNoteTypeOrderByNoteDateDescIdDesc(NoteType type)
    List<CreditDebitNote> findByOriginalTransactionId(Long originalTransactionId)
    List<CreditDebitNote> findByPartyIdOrderByNoteDateAscIdAsc(Long partyId)

    @Query("SELECT COALESCE(SUM(n.amount), 0) FROM CreditDebitNote n WHERE n.party.id = :partyId AND n.noteType = :type")
    BigDecimal sumByPartyAndType(@Param("partyId") Long partyId, @Param("type") NoteType type)
}
