package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class CashPaymentService {

    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository  // ← Add this!

    @Transactional
    CashPayment createCashPayment(CashPayment payment) {
        // Fetch managed Party
        def party = partyRepository.findById(payment.party.id)
                .orElseThrow { new RuntimeException("Party not found") }

        // Update advance balance (NOT regular balance)
//        if (payment.type == PaymentType.RECEIVED) {
//            party.advanceBalance += payment.amount  // Customer paid us advance
//        } else {
//            party.advanceBalance -= payment.amount  // We paid supplier advance
//        }

        String txnType = (payment.type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
        adjustAdvanceBalance(party, txnType, payment.amount, false)

        party.lastUpdated = new Date()
        partyRepository.save(party)

        // Assign managed Party back
        payment.party = party
        cashPaymentRepository.save(payment)
    }

    List<CashPayment> getAllCashPayments() {
        cashPaymentRepository.findAllByOrderByPaymentDateDesc()
    }

    Map calculateAvailableAdvance(Long partyId,
                                  BigDecimal dueAmount,
                                  String transactionType,
                                  Long transactionId = null) {

        println "\n--- [CALCULATE AVAILABLE ADVANCE] ---"
        println "Party ID: ${partyId}"
        println "Transaction Type: ${transactionType}"
        println "Due Amount: ${dueAmount}"
        println "Transaction ID: ${transactionId}"

        def party = partyRepository.findById(partyId)
                .orElseThrow { new RuntimeException("Party not found with id: $partyId") }

        BigDecimal totalAdvance = party.advanceBalance ?: 0.0
        println "Raw Party Advance Balance: ${totalAdvance}"

        BigDecimal usableAdvance = 0.0
        String displayText = ""
        BigDecimal maxAdvance = 0.0

        // ===== FOR EDIT MODE - SHOW EXISTING ADVANCE AMOUNT =====
// In edit mode, we need to consider:
// 1. The party's TOTAL advance balance
// 2. The current due amount
// 3. Any advance already used in THIS transaction

        if (transactionId) {
            println "EDIT MODE: Calculating available advance"
            def transaction = transactionRepository.findById(transactionId).orElse(null)

            if (transaction) {
                def existingAdvance = transaction.paymentHistory
                        ?.find { it.paymentMode == "ADVANCE" }
                        ?.amount ?: 0.0

                println "Existing advance used in this transaction: ${existingAdvance}"

                // Calculate TOTAL available advance from party (considering type)
                BigDecimal totalAvailableFromParty = 0.0
                if (transactionType == "SALE" && party.advanceBalance > 0) {
                    totalAvailableFromParty = party.advanceBalance
                } else if (transactionType == "PURCHASE" && party.advanceBalance < 0) {
                    totalAvailableFromParty = Math.abs(party.advanceBalance)
                }

                // Add back the existing advance since we're editing
                BigDecimal totalUsableAdvance = totalAvailableFromParty + existingAdvance

                // Max is min(totalUsableAdvance, current due)
                BigDecimal maxAllowed = Math.min(totalUsableAdvance, dueAmount ?: 0.0)

                println "Total available from party: ${totalAvailableFromParty}"
                println "Plus existing advance: +${existingAdvance}"
                println "Total usable: ${totalUsableAdvance}"
                println "Due amount: ${dueAmount}"
                println "Max allowed: ${maxAllowed}"

                return [
                        availableAdvance: totalUsableAdvance,
                        maxAdvance: maxAllowed,
                        displayText: "Available advance: ₹"
                ]
            }
        }
        else {
            // ===== FOR NEW TRANSACTION - CALCULATE AVAILABLE ADVANCE =====
            if (transactionType == "SALE") {
                if (totalAdvance > 0) {
                    usableAdvance = totalAdvance
                    displayText = "They paid advance: ₹"
                }
            } else if (transactionType == "PURCHASE") {
                if (totalAdvance < 0) {
                    usableAdvance = Math.abs(totalAdvance)
                    displayText = "We paid advance: ₹"
                }
            }
            maxAdvance = Math.min(usableAdvance, dueAmount ?: 0.0)
        }

        println "Usable Advance: ${usableAdvance}"
        println "Max Advance: ${maxAdvance}"
        println "--- [CALCULATE COMPLETE] ---\n"

        return [
                availableAdvance: usableAdvance,
                maxAdvance: maxAdvance,
                displayText: displayText
        ]
    }


    void adjustAdvanceBalance(Party party,
                              String transactionType,
                              BigDecimal amount,
                              boolean isUsage,
                              boolean isReversal = false) {

        println "\n--- [ADVANCE BALANCE ADJUSTMENT] ---"
        println "Party: ${party.name} (ID: ${party.id})"
        println "Transaction Type: ${transactionType}"
        println "Amount: ${amount}"
        println "Is Usage: ${isUsage}"
        println "Is Reversal: ${isReversal}"
        println "Current Advance Balance BEFORE: ${party.advanceBalance}"

        if (amount <= 0) {
            println "WARNING: Amount <= 0, skipping adjustment"
            return
        }

        if (isUsage) {
            if (!isReversal) {
                // USING advance (original)
                if (transactionType == "PURCHASE") {
                    party.advanceBalance += amount
                    println "USING advance for PURCHASE: +${amount}"
                } else if (transactionType == "SALE") {
                    party.advanceBalance -= amount
                    println "USING advance for SALE: -${amount}"
                }
            } else {
                // REVERSING usage (when deleting)
                if (transactionType == "PURCHASE") {
                    party.advanceBalance -= amount  // REVERSE: subtract what was added
                    println "REVERSING advance for PURCHASE: -${amount}"
                } else if (transactionType == "SALE") {
                    party.advanceBalance += amount  // REVERSE: add back what was subtracted
                    println "REVERSING advance for SALE: +${amount}"
                }
            }
        } else {
            // Direct advance entry (cash payment)
            if (transactionType == "SALE") {
                party.advanceBalance += amount
                println "DIRECT advance entry for SALE: +${amount}"
            } else if (transactionType == "PURCHASE") {
                party.advanceBalance -= amount
                println "DIRECT advance entry for PURCHASE: -${amount}"
            }
        }

        println "Current Advance Balance AFTER: ${party.advanceBalance}"
        party.lastUpdated = new Date()
        println "--- [ADVANCE ADJUSTMENT COMPLETE] ---\n"
    }



}