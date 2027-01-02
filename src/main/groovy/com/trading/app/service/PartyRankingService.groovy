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

    // Cap any caller-supplied limit at 1000. Groovy's .take(n) preallocates new ArrayList(n),
    // so .take(Integer.MAX_VALUE) OOMs the JVM; this guards every ranking method by construction.
    private static final int MAX_LIMIT = 1000
    private static int cap(int limit) { Math.min(Math.max(1, limit), MAX_LIMIT) }

    // NOTE: For consistency in multi-method reports, all methods should use the same asOfDate
    // If caller needs aging report + debtors report, pass asOfDate=LocalDate.now() explicitly to both
    // Calling within seconds will have similar dates; calling minutes apart may show different debtors

    /**
     * Top N parties that owe us money (SALE transactions with due amount).
     * Uses firm's overdueThresholdDays (default 30) to determine overdue status.
     */
    List<DebtorDTO> getTopDebtors(int limit = 10) {
        limit = cap(limit)
        List<Party> allParties = partyRepository.findAll()
        Integer overdueThresholdDays = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

        // Load ALL transactions ONCE (not per party)
        List<Transaction> allTxns = transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE && it.dueAmount > 0.0G }

        // Group by party in-memory
        java.time.LocalDate thresholdDate = java.time.LocalDate.now().minusDays(overdueThresholdDays)

        return allParties
            .collect { party ->
                List<Transaction> partyTxns = allTxns.findAll { it.party?.id == party.id }
                BigDecimal totalDue = partyTxns.sum { it.dueAmount ?: 0.0G } ?: 0.0G

                if (totalDue > 0.0G) {
                    int overdueTxns = partyTxns.count { thresholdDate.isAfter(it.transactionDate.toLocalDate()) }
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
            .sort { a, b -> b.totalDue <=> a.totalDue }
            .take(limit)
    }

    /** Parties that owe us (currentBalance > 0) and have a sale due older than the overdue threshold. */
    int countOverdueParties(List<Party> parties) {
        Integer overdueThresholdDays = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30
        java.time.LocalDate thresholdDate = java.time.LocalDate.now().minusDays(overdueThresholdDays)
        Set<Long> overdueIds = transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE && (it.dueAmount ?: 0.0G) > 0.0G && thresholdDate.isAfter(it.transactionDate.toLocalDate()) }
            .collect { it.party?.id }
            .findAll { it != null } as Set
        // An advance the party prepaid us covers their dues, so net it off before calling them overdue.
        return parties.count {
            it.id in overdueIds && ((it.currentBalance ?: 0.0G) - (it.advanceReceived ?: 0.0G)) > 0.0G
        } as int
    }

    /**
     * Top N parties we owe money to (PURCHASE transactions with due amount).
     * Uses firm's overdueThresholdDays (default 30) to determine overdue status.
     */
    List<CreditorDTO> getTopCreditors(int limit = 10) {
        limit = cap(limit)
        List<Party> allParties = partyRepository.findAll()
        Integer overdueThresholdDays = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

        // Load ALL transactions ONCE (not per party)
        List<Transaction> allTxns = transactionRepository.findAll()
            .findAll { it.type == TransactionType.PURCHASE && it.dueAmount > 0.0G }

        // Group by party in-memory
        java.time.LocalDate thresholdDate = java.time.LocalDate.now().minusDays(overdueThresholdDays)

        return allParties
            .collect { party ->
                List<Transaction> partyTxns = allTxns.findAll { it.party?.id == party.id }
                BigDecimal totalDue = partyTxns.sum { it.dueAmount ?: 0.0G } ?: 0.0G

                if (totalDue > 0.0G) {
                    int overdueTxns = partyTxns.count { thresholdDate.isAfter(it.transactionDate.toLocalDate()) }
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
            .sort { a, b -> b.totalDue <=> a.totalDue }
            .take(limit)
    }

    /**
     * Top N customers by total sales amount.
     */
    List<CustomerSalesDTO> getTopSalesCustomers(int limit = 10) {
        limit = cap(limit)
        List<Party> allParties = partyRepository.findAll()

        // Load ALL SALE transactions ONCE (not per party)
        List<Transaction> allSales = transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE }

        return allParties
            .collect { party ->
                List<Transaction> partySales = allSales.findAll { it.party?.id == party.id }
                BigDecimal totalSales = partySales.sum { it.amount ?: 0.0G } ?: 0.0G

                if (totalSales > 0.0G) {
                    new CustomerSalesDTO(
                        partyId: party.id,
                        partyName: party.name,
                        totalSales: totalSales,
                        totalPaid: partySales.sum { it.paidAmount ?: 0.0G } ?: 0.0G,
                        txnCount: partySales.size()
                    )
                } else {
                    null
                }
            }
            .findAll { it != null }
            .sort { a, b -> b.totalSales <=> a.totalSales }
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

        Integer threshold = firmSettingsService.getSettings()?.overdueThresholdDays ?: 30

        // Load ALL SALE transactions ONCE with due amount > 0
        List<Transaction> saleTxns = transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE && it.dueAmount > 0.0G }

        BigDecimal current = 0.0G           // 0-N days
        BigDecimal agedMid = 0.0G           // N+1 to 2N days
        BigDecimal agedPlus = 0.0G          // 2N+ days

        saleTxns.each { txn ->
            java.time.LocalDate txnDate = txn.transactionDate.toLocalDate()
            int daysOverdue = java.time.temporal.ChronoUnit.DAYS.between(txnDate, asOfDate)
            BigDecimal due = txn.dueAmount ?: 0.0G

            if (daysOverdue <= threshold) {
                current = (current + due).setScale(2, java.math.RoundingMode.HALF_UP)
            } else if (daysOverdue <= (threshold * 2)) {
                agedMid = (agedMid + due).setScale(2, java.math.RoundingMode.HALF_UP)
            } else {
                agedPlus = (agedPlus + due).setScale(2, java.math.RoundingMode.HALF_UP)
            }
        }

        return new AgingReportDTO(
            currentDue: current,
            agedMidDays: agedMid,
            agedPlusDays: agedPlus,
            totalOverdue: (current + agedMid + agedPlus).setScale(2, java.math.RoundingMode.HALF_UP),
            bucketLabel: "0-${threshold}d / ${threshold+1}-${threshold*2}d / ${threshold*2}+d"
        )
    }

    /**
     * Parties with largest advances (money paid upfront by them).
     * No N+1 issue here since Party is already loaded with all fields.
     */
    List<AdvanceDTO> getPartyAdvances(int limit = 10) {
        limit = cap(limit)
        partyRepository.findAll()
            .findAll { (it.advanceReceived ?: 0.0G) > 0.0G || (it.advanceGiven ?: 0.0G) > 0.0G }
            .collect { party ->
                new AdvanceDTO(
                    partyId: party.id,
                    partyName: party.name,
                    advanceReceived: party.advanceReceived ?: 0.0G,
                    advanceGiven: party.advanceGiven ?: 0.0G,
                    netAdvanceBalance: party.advanceBalance ?: 0.0G
                )
            }
            .sort { a, b ->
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
