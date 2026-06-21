package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.*
import com.trading.app.util.BalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * OffsetService — handles multi-party offset calculations and settlements.
 * Enables circular payment scenarios where multiple parties can offset their
 * mutual debts to minimize actual cash payments.
 *
 * Example: If A owes B 100, B owes C 150, and C owes A 75:
 * • A still owes B: 25 (100 - 75)
 * • C still owes B: 50 (150 - 75)
 * • No cash flows between A↔C (fully offset)
 */
@Service
class OffsetService {

    @Autowired PartyRepository              partyRepository
    @Autowired TransactionRepository        transactionRepository
    @Autowired CashPaymentRepository        cashPaymentRepository
    @Autowired AccountRepository            accountRepository
    @Autowired BalanceCalculator            balanceCalculator
    @Autowired InputValidator               inputValidator
    @Autowired CashPaymentService           cashPaymentService

    // ─── OFFSET CALCULATION ──────────────────────────────────────────────────

    /**
     * Calculate offset potential between two specific parties.
     * Shows how much of their mutual debt can be offset.
     *
     * @param partyAId First party
     * @param partyBId Second party
     * @return Offset analysis with settlement amount needed
     */
    @Transactional(readOnly = true)
    Map calculatePairwiseOffset(Long partyAId, Long partyBId) {
        def partyA = partyRepository.findById(partyAId)
            .orElseThrow { new RuntimeException("Party A not found: $partyAId") }
        def partyB = partyRepository.findById(partyBId)
            .orElseThrow { new RuntimeException("Party B not found: $partyBId") }

        // A's transactions: what does A owe to B (PURCHASES from B), what does B owe to A (SALES to B)
        def aTransactions = transactionRepository.findByPartyId(partyAId)

        // B's transactions: what does B owe to A (PURCHASES from A), what does A owe to B (SALES from A)
        def bTransactions = transactionRepository.findByPartyId(partyBId)

        // Calculate net position between A and B
        // Positive = A owes B, Negative = B owes A
        BigDecimal aOwesB = 0.0   // PURCHASES from B (A receiving goods)
        BigDecimal bOwesA = 0.0   // SALES to B (B receiving goods)

        aTransactions.each { txn ->
            if (txn.type == TransactionType.PURCHASE) {
                aOwesB += txn.dueAmount  // A owes for goods received
            } else if (txn.type == TransactionType.SALE) {
                bOwesA += txn.dueAmount  // B owes for goods received
            }
        }

        // Net calculation
        BigDecimal netPosition = aOwesB - bOwesA
        BigDecimal offsetAmount = netPosition.abs()

        return [
            partyA: partyA,
            partyB: partyB,
            aOwesB: aOwesB,
            bOwesA: bOwesA,
            netPosition: netPosition,
            netPositionSign: netPosition > 0 ? "A owes B" : netPosition < 0 ? "B owes A" : "Offset",
            offsetAmount: offsetAmount,
            offsetablePercentage: (aOwesB + bOwesA) > 0 ?
                ((offsetAmount / (aOwesB + bOwesA)) * 100).setScale(1, BigDecimal.ROUND_HALF_UP) : 0,
            canFullyOffset: offsetAmount == 0,
            recommendation: netPosition == 0 ? "Fully offset — no payment needed" :
                           netPosition > 0 ? "A should pay B: ₹${offsetAmount}" :
                           "B should pay A: ₹${offsetAmount}"
        ]
    }

    /**
     * Calculate multi-party offset for a group of parties.
     * Determines the net settlement positions across all parties in the group.
     * Useful for finding optimal settlement patterns with multiple parties.
     *
     * @param partyIds List of party IDs to include in offset analysis
     * @return Settlement matrix showing who owes whom and optimized net positions
     */
    @Transactional(readOnly = true)
    Map calculateMultiPartyOffset(List<Long> partyIds) {
        if (partyIds.size() < 2) {
            throw new RuntimeException("At least 2 parties required for multi-party offset")
        }

        def parties = partyRepository.findAllById(partyIds)
        if (parties.size() != partyIds.size()) {
            throw new RuntimeException("One or more parties not found")
        }

        // Build net position matrix: [partyA][partyB] = amount partyA owes partyB
        def positionMatrix = [:]
        parties.each { pA ->
            positionMatrix[pA.id] = [:]
            parties.each { pB ->
                if (pA.id != pB.id) {
                    positionMatrix[pA.id][pB.id] = 0.0
                }
            }
        }

        // Calculate pairwise positions
        parties.each { partyA ->
            parties.each { partyB ->
                if (partyA.id != partyB.id) {
                    def txns = transactionRepository.findByPartyId(partyA.id)
                    def aPurchasedFromB = txns
                        .findAll { it.type == TransactionType.PURCHASE }
                        .sum { it.dueAmount } ?: 0.0
                    def aSoldToB = txns
                        .findAll { it.type == TransactionType.SALE }
                        .sum { it.dueAmount } ?: 0.0

                    // A owes B for purchases, B owes A for sales (so we subtract sales from purchases)
                    positionMatrix[partyA.id][partyB.id] = aPurchasedFromB - aSoldToB
                }
            }
        }

        // Calculate net positions (sum each row - sum each column)
        def netPositions = [:]
        parties.each { p ->
            BigDecimal owes = positionMatrix[p.id].values().sum { it > 0 ? it : 0.0 } ?: 0.0
            BigDecimal isOwed = positionMatrix[p.id].values().sum { it < 0 ? -it : 0.0 } ?: 0.0
            netPositions[p.id] = isOwed - owes  // Positive = owed to them, Negative = they owe
        }

        // Calculate total offset potential
        BigDecimal totalExposure = positionMatrix.values()
            .collect { row -> row.values().sum { it > 0 ? it : 0.0 } ?: 0.0 }
            .sum() ?: 0.0

        BigDecimal offsetPotential = totalExposure - netPositions.values()
            .collect { it < 0 ? -it : 0.0 }
            .sum() ?: 0.0

        return [
            parties: parties.collect { [id: it.id, name: it.name] },
            positionMatrix: positionMatrix,
            netPositions: parties.collect { p ->
                [
                    party: [id: p.id, name: p.name],
                    netPosition: netPositions[p.id],
                    status: netPositions[p.id] > 0 ? "Should receive" : netPositions[p.id] < 0 ? "Should pay" : "Neutral"
                ]
            },
            totalExposure: totalExposure,
            offsetPotential: offsetPotential,
            offsetPercentage: totalExposure > 0 ?
                ((offsetPotential / totalExposure) * 100).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
        ]
    }

    /**
     * Execute a bilateral offset between two parties.
     * Reduces their mutual debt and applies payment records accordingly.
     *
     * @param partyAId Party A ID
     * @param partyBId Party B ID
     * @param accountId Account to record offset in
     * @param offsetDate Date of offset
     * @return Offset execution result with updated balances
     */
    @Transactional
    Map executeBilateralOffset(Long partyAId, Long partyBId, Long accountId, LocalDate offsetDate = null) {
        def partyA = partyRepository.findByIdForUpdate(partyAId)
            .orElseThrow { new RuntimeException("Party A not found: $partyAId") }
        def partyB = partyRepository.findByIdForUpdate(partyBId)
            .orElseThrow { new RuntimeException("Party B not found: $partyBId") }

        def account = accountRepository.findById(accountId)
            .orElseThrow { new RuntimeException("Account not found: $accountId") }

        // Calculate pairwise offset
        def offsetAnalysis = calculatePairwiseOffset(partyAId, partyBId)

        if (offsetAnalysis.offsetAmount == 0) {
            return [
                success: true,
                message: "Parties are fully offset — no payment needed",
                offsetAmount: 0,
                partyANewBalance: partyA.currentBalance,
                partyBNewBalance: partyB.currentBalance
            ]
        }

        BigDecimal offsetAmount = offsetAnalysis.offsetAmount
        inputValidator.validateAmount(offsetAmount)

        offsetDate = offsetDate ?: LocalDate.now()

        // Create offset payment records for both parties
        def offsetPaymentA = new CashPayment(
            party: partyA,
            type: offsetAnalysis.netPosition > 0 ? PaymentType.PAID : PaymentType.RECEIVED,
            amount: offsetAmount,
            paymentMode: PaymentMode.CASH,
            description: "Offset with party: ${partyB.name}",
            paymentDate: offsetDate,
            account: account,
            remarks: "Multi-party offset settlement"
        )

        def offsetPaymentB = new CashPayment(
            party: partyB,
            type: offsetAnalysis.netPosition > 0 ? PaymentType.RECEIVED : PaymentType.PAID,
            amount: offsetAmount,
            paymentMode: PaymentMode.CASH,
            description: "Offset with party: ${partyA.name}",
            paymentDate: offsetDate,
            account: account,
            remarks: "Multi-party offset settlement"
        )

        cashPaymentService.createCashPayment(offsetPaymentA)
        cashPaymentService.createCashPayment(offsetPaymentB)

        // Recalculate both parties' balances
        def txnsA = transactionRepository.findByPartyId(partyAId)
        balanceCalculator.recalculatePartyBalance(partyA, txnsA)
        partyRepository.save(partyA)

        def txnsB = transactionRepository.findByPartyId(partyBId)
        balanceCalculator.recalculatePartyBalance(partyB, txnsB)
        partyRepository.save(partyB)

        return [
            success: true,
            message: "Bilateral offset executed successfully",
            partyA: [id: partyA.id, name: partyA.name, newBalance: partyA.currentBalance],
            partyB: [id: partyB.id, name: partyB.name, newBalance: partyB.currentBalance],
            offsetAmount: offsetAmount,
            netPosition: offsetAnalysis.netPosition,
            payerParty: offsetAnalysis.netPosition > 0 ? partyA.name : partyB.name
        ]
    }

    // ─── OFFSET ANALYSIS & REPORTING ────────────────────────────────────────

    /**
     * Get offset potential for all parties in the system.
     * Shows which party pairs have the most opportunity for circular offsets.
     */
    @Transactional(readOnly = true)
    List<Map> getTopOffsetOpportunities(Integer limit = 10) {
        def allParties = partyRepository.findAll()

        if (allParties.size() < 2) {
            return []
        }

        def opportunities = []

        // Analyze all pairwise combinations
        for (int i = 0; i < allParties.size(); i++) {
            for (int j = i + 1; j < allParties.size(); j++) {
                def offset = calculatePairwiseOffset(allParties[i].id, allParties[j].id)
                if (offset.offsetAmount > 0) {
                    opportunities << [
                        partyA: offset.partyA.name,
                        partyB: offset.partyB.name,
                        offsetAmount: offset.offsetAmount,
                        offsetablePercentage: offset.offsetablePercentage,
                        recommendation: offset.recommendation
                    ]
                }
            }
        }

        // Sort by offset amount descending and limit
        return opportunities.sort { -it.offsetAmount }.take(limit)
    }

    /**
     * Get comprehensive offset report for a specific party.
     * Shows all offset opportunities with other parties.
     */
    @Transactional(readOnly = true)
    Map getPartyOffsetReport(Long partyId) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found: $partyId") }

        def allParties = partyRepository.findAll()
        def otherParties = allParties.findAll { it.id != partyId }

        def offsetOpportunities = otherParties.collect { otherParty ->
            def offset = calculatePairwiseOffset(partyId, otherParty.id)
            return [
                counterparty: otherParty.name,
                offsetAmount: offset.offsetAmount,
                recommendation: offset.recommendation
            ]
        }.findAll { it.offsetAmount > 0 }

        BigDecimal totalOffsetPotential = offsetOpportunities.sum { it.offsetAmount } ?: 0.0

        return [
            party: party,
            totalOffsetPotential: totalOffsetPotential,
            offsetOpportunities: offsetOpportunities.sort { -it.offsetAmount },
            currentBalance: party.currentBalance
        ]
    }
}
