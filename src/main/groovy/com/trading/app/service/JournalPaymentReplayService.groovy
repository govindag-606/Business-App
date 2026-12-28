package com.trading.app.service

import com.trading.app.entity.ledger.PaymentHistory
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.FinancialYears
import groovy.transform.PackageScope
import org.springframework.stereotype.Service

/**
 * Backfill of the vouchers for payments made after the invoice. Mirrors
 * PaymentService.postJournalForAdditionalPayment. Runs inside the caller's transaction.
 */
@Service
class JournalPaymentReplayService {

    @PackageScope final JournalService journalService
    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final TransactionRepository transactionRepository

    JournalPaymentReplayService(JournalService journalService,
                                JournalEntryRepository journalEntryRepository,
                                PartyLedgerAccountService partyLedgerAccountService,
                                TransactionRepository transactionRepository) {
        this.journalService = journalService
        this.journalEntryRepository = journalEntryRepository
        this.partyLedgerAccountService = partyLedgerAccountService
        this.transactionRepository = transactionRepository
    }

    int replayPayments() {
        int posted = 0
        transactionRepository.findAll().each { tx ->
            tx.paymentHistory?.each { PaymentHistory ph ->
                // Not posted here: advances (own replay), the initial payment (part of the invoice
                // voucher) and settlements (no journal live).
                if (ph.paymentMode == PaymentMode.ADVANCE) return
                if (ph.remarks == TransactionService.INITIAL_PAYMENT_REMARK || ph.remarks == "Settlement payment") return
                if (ph.account == null) return
                def ref = "payment:${ph.id}" as String
                if (!journalEntryRepository.findBySourceRef(ref).isEmpty()) return

                def partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)
                def lines = (tx.type == TransactionType.SALE)
                    ? [ journalService.debit (ph.account,  ph.amount), journalService.credit(partyLedger, ph.amount) ]
                    : [ journalService.debit (partyLedger, ph.amount), journalService.credit(ph.account,  ph.amount) ]
                journalService.post(
                    VoucherType.PAYMENT, ph.paymentDate,
                    "Payment on ${tx.invoiceNumber ?: ('#' + tx.id)} — ${tx.party.name}",
                    lines, null, ref, FinancialYears.labelOf(ph.paymentDate)
                )
                posted++
            }
        }
        return posted
    }
}
