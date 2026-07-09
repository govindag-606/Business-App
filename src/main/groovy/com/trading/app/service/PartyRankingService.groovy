package com.trading.app.service

import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class PartyRankingService {

    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository

    /**
     * Top N parties that owe us money (SALE transactions with due amount).
     */
    List<DebtorDTO> getTopDebtors(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()

        return allParties
            .map { party ->
                // Sum of all SALE transaction due amounts
                BigDecimal totalDue = transactionRepository.findAll()
                    .findAll { it.type == TransactionType.SALE && it.party?.id == party.id }
                    .sum { it.dueAmount ?: 0.0G } ?: 0.0G

                if (totalDue > 0.0G) {
                    // Count overdue (transactions older than 30 days)
                    int overdueTxns = transactionRepository.findAll()
                        .findAll { it.type == TransactionType.SALE && it.party?.id == party.id && it.dueAmount > 0.0G }
                        .count { java.time.LocalDate.now().minusDays(30).isAfter(it.transactionDate.toLocalDate()) }

                    new DebtorDTO(
                        partyId: party.id,
                        partyName: party.name,
                        totalDue: totalDue,
                        overdueTxns: overdueTxns,
                        advanceBalance: party.advanceBalance ?: 0.0G
                    )
                } else {
                    null
                }
            }
            .findAll { it != null }
            .sort { a, b -> b.totalDue <=> a.totalDue }  // Highest debt first
            .take(limit)
    }

    /**
     * Top N parties we owe money to (PURCHASE transactions with due amount).
     */
    List<CreditorDTO> getTopCreditors(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()

        return allParties
            .map { party ->
                // Sum of all PURCHASE transaction due amounts (what we owe them)
                BigDecimal totalDue = transactionRepository.findAll()
                    .findAll { it.type == TransactionType.PURCHASE && it.party?.id == party.id }
                    .sum { it.dueAmount ?: 0.0G } ?: 0.0G

                if (totalDue > 0.0G) {
                    // Count overdue (we're late paying)
                    int overdueTxns = transactionRepository.findAll()
                        .findAll { it.type == TransactionType.PURCHASE && it.party?.id == party.id && it.dueAmount > 0.0G }
                        .count { java.time.LocalDate.now().minusDays(30).isAfter(it.transactionDate.toLocalDate()) }

                    new CreditorDTO(
                        partyId: party.id,
                        partyName: party.name,
                        totalDue: totalDue,
                        overdueTxns: overdueTxns,
                        advanceBalance: party.advanceBalance ?: 0.0G
                    )
                } else {
                    null
                }
            }
            .findAll { it != null }
            .sort { a, b -> b.totalDue <=> a.totalDue }  // Highest liability first
            .take(limit)
    }

    /**
     * Top N customers by total sales amount.
     */
    List<CustomerSalesDTO> getTopSalesCustomers(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()

        return allParties
            .map { party ->
                BigDecimal totalSales = transactionRepository.findAll()
                    .findAll { it.type == TransactionType.SALE && it.party?.id == party.id }
                    .sum { it.amount ?: 0.0G } ?: 0.0G

                if (totalSales > 0.0G) {
                    new CustomerSalesDTO(
                        partyId: party.id,
                        partyName: party.name,
                        totalSales: totalSales,
                        totalPaid: transactionRepository.findAll()
                            .findAll { it.type == TransactionType.SALE && it.party?.id == party.id }
                            .sum { it.paidAmount ?: 0.0G } ?: 0.0G,
                        txnCount: transactionRepository.findAll()
                            .count { it.type == TransactionType.SALE && it.party?.id == party.id }
                    )
                } else {
                    null
                }
            }
            .findAll { it != null }
            .sort { a, b -> b.totalSales <=> a.totalSales }  // Highest sales first
            .take(limit)
    }

    /**
     * Parties with largest advances (money paid upfront by them).
     */
    List<AdvanceDTO> getPartyAdvances(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()
            .findAll { (it.advanceReceived ?: 0.0G) > 0.0G || (it.advanceGiven ?: 0.0G) > 0.0G }

        return allParties
            .map { party ->
                new AdvanceDTO(
                    partyId: party.id,
                    partyName: party.name,
                    advanceReceived: party.advanceReceived ?: 0.0G,  // They prepaid us
                    advanceGiven: party.advanceGiven ?: 0.0G,        // We prepaid them
                    netAdvanceBalance: party.advanceBalance ?: 0.0G   // Signed: +ve if they owe, -ve if we owe
                )
            }
            .sort { a, b ->
                // Sort by absolute advance amount (either direction)
                def aTotal = (a.advanceReceived + a.advanceGiven).abs()
                def bTotal = (b.advanceReceived + b.advanceGiven).abs()
                bTotal <=> aTotal
            }
            .take(limit)
    }
}

// DTOs

class DebtorDTO {
    Long partyId
    String partyName
    BigDecimal totalDue
    int overdueTxns  // Transactions overdue by 30+ days
    BigDecimal advanceBalance  // Can offset against due

    @Override
    String toString() {
        "₹$totalDue due from $partyName ($overdueTxns overdue txns)"
    }
}

class CreditorDTO {
    Long partyId
    String partyName
    BigDecimal totalDue
    int overdueTxns
    BigDecimal advanceBalance  // Can offset against due

    @Override
    String toString() {
        "₹$totalDue owed to $partyName ($overdueTxns overdue txns)"
    }
}

class CustomerSalesDTO {
    Long partyId
    String partyName
    BigDecimal totalSales
    BigDecimal totalPaid
    int txnCount

    BigDecimal getOutstanding() {
        totalSales - totalPaid
    }

    BigDecimal getAvgTransactionValue() {
        txnCount > 0 ? (totalSales / txnCount).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G
    }

    @Override
    String toString() {
        "₹$totalSales sales from $partyName ($txnCount txns, ₹${getOutstanding()} due)"
    }
}

class AdvanceDTO {
    Long partyId
    String partyName
    BigDecimal advanceReceived  // They prepaid
    BigDecimal advanceGiven     // We prepaid
    BigDecimal netAdvanceBalance

    @Override
    String toString() {
        String direction = netAdvanceBalance > 0 ? "they owe" : "we owe"
        "₹${netAdvanceBalance.abs()} $direction ($partyName)"
    }
}
