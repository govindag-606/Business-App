package com.trading.app.repository

import com.trading.app.entity.ledger.BankStatementLine
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface BankStatementLineRepository extends JpaRepository<BankStatementLine, Long> {
    List<BankStatementLine> findByAccountIdOrderByBankDateAscIdAsc(Long accountId)

    // [id, party id], to see which entries of one day are of one party
    @Query("SELECT t.id, t.party.id FROM Transaction t")
    List<Object[]> partiesOfBills()

    @Query("SELECT p.id, p.transaction.party.id FROM PaymentHistory p")
    List<Object[]> partiesOfPayments()

    @Query("SELECT c.id, c.party.id FROM CashPayment c")
    List<Object[]> partiesOfReceipts()
}
