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
    @Autowired FirmSettingsService firmSettingsService

    // NOTE: For consistency in multi-method reports, all methods should use the same asOfDate
    // If caller needs aging report + debtors report, pass asOfDate=LocalDate.now() explicitly to both
    // Calling within seconds will have similar dates; calling minutes apart may show different debtors

    /**
     * Top N parties that owe us money (SALE transactions with due amount).
     * Uses firm's overdueThresholdDays (default 30) to determine overdue status.
     */
    List<DebtorDTO> getTopDebtors(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()
        Integer overdueThresholdDays = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

        return allParties
            .map { party ->
                // Sum of all SALE transaction due amounts
                BigDecimal totalDue = transactionRepository.findAll()
                    .findAll { it.type == TransactionType.SALE && it.party?.id == party.id }
                    .sum { it.dueAmount ?: 0.0G } ?: 0.0G

                if (totalDue > 0.0G) {
                    // Count overdue (transactions older than firm's threshold)
                    int overdueTxns = transactionRepository.findAll()
                        .findAll { it.type == TransactionType.SALE && it.party?.id == party.id && it.dueAmount > 0.0G }
                        .count { java.time.LocalDate.now().minusDays(overdueThresholdDays).isAfter(it.transactionDate.toLocalDate()) }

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
     * Uses firm's overdueThresholdDays (default 30) to determine overdue status.
     */
    List<CreditorDTO> getTopCreditors(int limit = 10) {
        List<Party> allParties = partyRepository.findAll()
        Integer overdueThresholdDays = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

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
                        .count { java.time.LocalDate.now().minusDays(overdueThresholdDays).isAfter(it.transactionDate.toLocalDate()) }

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
     * Aging report: breakdown of receivables by days overdue.
     * Buckets: 0-N days (current), N+1-2N days (aged), 2N+ days (seriously overdue).
     * Uses firm's overdueThresholdDays to determine bucket boundaries.
     * @param asOfDate Report date (default today); use fixed date for consistent multi-call reports
     */
    AgingReportDTO getReceivablesAgingReport(java.time.LocalDate asOfDate = null) {
        if (asOfDate == null) asOfDate = java.time.LocalDate.now()

        List<Party> allParties = partyRepository.findAll()
        Integer threshold = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

        BigDecimal current = 0.0G           // 0-N days
        BigDecimal agedMid = 0.0G           // N+1 to 2N days
        BigDecimal agedPlus = 0.0G          // 2N+ days

        allParties.each { party ->
            transactionRepository.findAll()
                .findAll { it.type == TransactionType.SALE && it.party?.id == party.id && it.dueAmount > 0.0G }
                .each { txn ->
                    java.time.LocalDate txnDate = txn.transactionDate.toLocalDate()
                    int daysOverdue = java.time.temporal.ChronoUnit.DAYS.between(txnDate, asOfDate)
                    BigDecimal due = txn.dueAmount ?: 0.0G

                    if (daysOverdue <= threshold) {
                        current += due
                    } else if (daysOverdue <= (threshold * 2)) {
                        agedMid += due
                    } else {
                        agedPlus += due
                    }
                }
        }

        return new AgingReportDTO(
            currentDue: current,
            agedMidDays: agedMid,
            agedPlusDays: agedPlus,
            totalOverdue: current + agedMid + agedPlus,
            bucketLabel: "0-${threshold}d / ${threshold+1}-${threshold*2}d / ${threshold*2}+d"
        )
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

class AgingReportDTO {
    BigDecimal currentDue      // 0-N days (not yet overdue)
    BigDecimal agedMidDays     // N+1 to 2N days (moderately overdue)
    BigDecimal agedPlusDays    // 2N+ days (seriously overdue)
    BigDecimal totalOverdue
    String bucketLabel         // e.g., "0-30d / 31-60d / 60+d" showing actual thresholds used

    @Override
    String toString() {
        """
Receivables Aging (${bucketLabel ?: 'N/A'})
  Current:     ₹$currentDue
  Mid-term:    ₹$agedMidDays
  Long-term:   ₹$agedPlusDays
  Total Due:   ₹$totalOverdue
        """.stripIndent()
    }
}
