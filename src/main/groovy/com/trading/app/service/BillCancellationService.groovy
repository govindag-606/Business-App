package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException
import com.trading.app.repository.CreditDebitNoteRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Cancels a saved bill. GST numbering must not have unexplained gaps, so the bill is not deleted: it keeps its number,
 * counts for nothing, and its vouchers stay in the day book next to their reversals.
 *
 * The reversals carry the bill's own date, like a corrected bill: the month of the bill then shows what was really
 * sold, and this month's sales and GST are not lowered by an old mistake.
 */
@Service
class BillCancellationService {

    private final TransactionRepository transactionRepository
    private final PartyRepository partyRepository
    private final CreditDebitNoteRepository noteRepository
    private final JournalService journalService
    private final InventoryService inventoryService
    private final BalanceCalculator balanceCalculator
    private final FinancialYearService financialYearService

    BillCancellationService(TransactionRepository transactionRepository, PartyRepository partyRepository,
                            CreditDebitNoteRepository noteRepository, JournalService journalService,
                            InventoryService inventoryService, BalanceCalculator balanceCalculator,
                            FinancialYearService financialYearService) {
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.noteRepository = noteRepository
        this.journalService = journalService
        this.inventoryService = inventoryService
        this.balanceCalculator = balanceCalculator
        this.financialYearService = financialYearService
    }

    @Transactional
    Transaction cancel(Long id) {
        Long partyId = transactionRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Transaction not found: ${id}") }.party.id
        // Party first, then the bill: the order every payment takes its locks in.
        def party = partyRepository.findByIdForUpdate(partyId).get()
        def bill = transactionRepository.findByIdWithPaymentsForUpdate(id).get()

        if (bill.cancelledAt != null) throw new ValidationException("This bill is already cancelled.")
        if (financialYearService.isClosed(bill.financialYear))
            throw new ValidationException("Cannot cancel a bill of closed financial year ${bill.financialYear}. Give a credit or debit note in the current year instead.")
        if (bill.paymentHistory) {
            BigDecimal paid = bill.paymentHistory.sum { it.amount }
            throw new ValidationException("₹${paid} is paid on this bill. Open the bill and delete its payments first, then cancel it.")
        }
        def note = noteRepository.findByOriginalTransactionId(id)[0]
        if (note) throw new ValidationException("Note ${note.noteNumber} was given on this bill, so it can no longer be cancelled. Give a note for the rest instead.")

        def closedBefore = inventoryService.closedYearCosts(bill.product)
        ["transaction:${id}", "inventoryIn:${id}", "cogs:${id}"].each {
            journalService.reverseBySourceRef(it as String, bill.transactionDate.toLocalDate(), bill.financialYear)
        }
        bill.cancelledAt = new Date()
        bill.gstAmount = 0.0G
        bill.roundOff = 0.0G
        bill.calculateAmount()
        bill.updatePaymentState()
        transactionRepository.saveAndFlush(bill)

        if (bill.transactionCategory == TransactionCategory.STOCK) inventoryService.recalculate(bill.product, closedBefore)
        balanceCalculator.recalculatePartyBalance(party, transactionRepository.findByPartyId(party.id))
        partyRepository.save(party)
        return bill
    }
}
