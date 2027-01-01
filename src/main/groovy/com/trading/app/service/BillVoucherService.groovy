package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.*
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.JournalEntryRepository
import org.springframework.stereotype.Service

/** The vouchers a bill posts: the invoice itself, its first payment, goods into stock, and advance used on it. */
@Service
class BillVoucherService {

    // Key used on PaymentHistory.remarks to identify the tx's initial (create-time) payment.
    static final String INITIAL_PAYMENT_REMARK = "Initial payment"

    @PackageScope final JournalService journalService
    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final AdvanceService advanceService
    @PackageScope final FinancialYearService financialYearService

    BillVoucherService(JournalService journalService, JournalEntryRepository journalEntryRepository, AccountRepository accountRepository,
                       PartyLedgerAccountService partyLedgerAccountService, AdvanceService advanceService, FinancialYearService financialYearService) {
        this.journalService = journalService
        this.journalEntryRepository = journalEntryRepository
        this.accountRepository = accountRepository
        this.partyLedgerAccountService = partyLedgerAccountService
        this.advanceService = advanceService
        this.financialYearService = financialYearService
    }

    // Phase 1b dual-write: mirror the newly-created Sale / Purchase as a balanced
    // JournalEntry. Collapsed voucher shape (Tally-style — one voucher per invoice,
    // with the initial payment baked in as additional lines):
    //
    //   SALE, no initial payment:
    //     Dr Debtor(party)      amount
    //     Cr Sales              amount
    //
    //   SALE with partial initial payment of P:
    //     Dr Debtor(party)      amount − P
    //     Dr Bank/Cash          P
    //     Cr Sales              amount
    //
    //   PURCHASE, no initial payment:
    //     Dr Purchases          amount
    //     Cr Creditor(party)    amount
    //
    //   PURCHASE with partial payment of P:
    //     Dr Purchases          amount
    //     Cr Creditor(party)    amount − P
    //     Cr Bank/Cash          P
    //
    // Advance payments (paymentMode=ADVANCE) are NOT captured here — Phase 4 adds
    // Customer Advances as a proper LIABILITY account and posts them correctly.
    // Edits go through repost, which deletes the prior journal and
    // calls this method again — stale journals are no longer a concern.
    void post(Transaction tx, BigDecimal initialPayment, Account initialPaymentAccount) {
        postMainVoucher(tx, initialPayment, initialPaymentAccount)
            // Cost of goods sold is posted by InventoryService.recalculate, which values the stock.

            // JM1 + A3 (owner-approved 2026-12-30): perpetual inventory IN for a STOCK purchase.
            // Transfer the NET purchase cost (qty × rate − discount, excluding GST) from the
            // Purchases ledger into Inventory (ASSET) so Inventory carries the real asset value
            // and the Purchases ledger nets to zero for pure stock buys.
            //   Dr Inventory (ASSET)  /  Cr Purchases (EXPENSE)   = net taxable
            // Multi-line bills (lineItems) sum taxable values across lines.
            if (tx.type == TransactionType.PURCHASE
                && tx.transactionCategory == TransactionCategory.STOCK) {
                BigDecimal stockValue = taxableValueForStock(tx)
                if (stockValue.signum() > 0) {
                    Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
                    Account purchases = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Purchases")
                    if (inventory != null) {
                        journalService.post(
                            VoucherType.JOURNAL, tx.transactionDate.toLocalDate(),
                            "Stock in: ${tx.product?.name ?: 'items'}${tx.quantity ? ' × ' + tx.quantity : ''}",
                            [ journalService.debit (inventory,     stockValue),
                              journalService.credit(purchases,     stockValue) ],
                            null, "inventoryIn:${tx.id}" as String, tx.financialYear
                        )
                    }
                }
            }
    }

    // Net taxable value a STOCK purchase posts to Inventory — qty × rate − discount, excluding GST.
    // For multi-line bills, sums each line's taxable portion. A3: discount must reduce stock cost.
    private BigDecimal taxableValueForStock(Transaction tx) {
        if (tx.lineItems?.size() > 0) {
            return (tx.lineItems.sum { li ->
                BigDecimal q = (li.quantity ?: 0.0G) as BigDecimal
                BigDecimal r = (li.rate     ?: 0.0G) as BigDecimal
                BigDecimal d = (li.discountAmount ?: 0.0G) as BigDecimal
                (q * r - d).max(0.0G)
            } ?: 0.0G) as BigDecimal
        }
        BigDecimal q = (tx.quantity ?: 0.0G)
        BigDecimal r = (tx.rate ?: 0.0G)
        BigDecimal d = (tx.discountAmount ?: 0.0G)
        return (q * r - d).max(0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
    }

    // The invoice voucher itself (sourceRef "transaction:{id}"), including any initial-payment leg.
    private void postMainVoucher(Transaction tx, BigDecimal initialPayment, Account initialPaymentAccount) {
        String controlName = (tx.type == TransactionType.SALE) ? "Sales" : "Purchases"
            Account controlLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(controlName)
            if (controlLedger == null) {
                throw new IllegalStateException("Chart account '${controlName}' not seeded; cannot post journal for ${tx.type} tx ${tx.id}")
            }
            Account partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)

            // GST handling: multi-line invoices carry per-line gstAmount; single-line
            // transactions use tx.gstAmount. When present, post the GST leg against GST
            // Output (sale) / GST Input (purchase) so revenue stays net of tax and the
            // GST liability/credit appears on the Balance Sheet.
            BigDecimal gstTotal = (tx.lineItems?.size() > 0)
                ? ((tx.lineItems.sum { (it.gstAmount ?: 0.0G) } ?: 0.0G) as BigDecimal)
                : (tx.gstAmount ?: 0.0G)
            BigDecimal roundOff  = tx.roundOff ?: 0.0G     // sales only
            BigDecimal netAmount = (tx.amount ?: 0.0G) - gstTotal - roundOff
            BigDecimal totalWithGst = tx.amount ?: 0.0G    // includes GST and round-off
            BigDecimal paid      = initialPayment ?: 0.0G
            BigDecimal remainder = totalWithGst - paid

            Account gstLedger = null
            if (gstTotal.signum() > 0) {
                String gstName = (tx.type == TransactionType.SALE) ? "GST Output" : "GST Input"
                gstLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(gstName)
                if (gstLedger == null) {
                    throw new IllegalStateException("Chart account '${gstName}' not seeded; cannot post GST journal for ${tx.type} tx ${tx.id}")
                }
            }

            List<JournalLine> lines = []
            if (tx.type == TransactionType.SALE) {
                if (remainder.signum() > 0) lines << journalService.debit (partyLedger,            remainder)
                if (paid.signum()      > 0) lines << journalService.debit (initialPaymentAccount, paid)
                lines                                 << journalService.credit(controlLedger,     netAmount)
                if (gstTotal.signum() > 0) lines    << journalService.credit(gstLedger,          gstTotal)
                if (roundOff.signum() != 0) {
                    Account rounding = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Round Off")
                    lines << (roundOff.signum() > 0 ? journalService.credit(rounding, roundOff) : journalService.debit(rounding, roundOff.abs()))
                }
            } else {
                lines << journalService.debit(controlLedger, netAmount)
                if (gstTotal.signum() > 0) lines    << journalService.debit (gstLedger,          gstTotal)   // GST Input is ASSET (ITC receivable)
                if (remainder.signum() > 0) lines << journalService.credit(partyLedger,            remainder)
                if (paid.signum()      > 0) lines << journalService.credit(initialPaymentAccount, paid)
            }

            journalService.post(
                (tx.type == TransactionType.SALE ? VoucherType.SALE : VoucherType.PURCHASE),
                tx.transactionDate.toLocalDate(),
                tx.remarks ?: "${tx.type.name()} — ${tx.party.name}",
                lines,
                tx.invoiceNumber,
                "transaction:${tx.id}" as String,
                tx.financialYear
            )
    }

    // The bill's own vouchers, rebuilt from the bill as it now stands (never from what a form happened to send).
    void repost(Transaction tx) {
        deleteJournalForTransaction(tx.id)
        def initial = initialPaymentOf(tx)
        post(tx, initial?.amount ?: 0.0G, initial?.account)
        def advance = tx.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }
        if (advance?.amount?.signum() > 0) advanceService.postAdvanceApplicationJournal(tx, advance.amount, advance.paymentDate)
    }

    // The payment made while billing: its bank/cash leg sits inside the bill's own voucher. A payment typed in
    // later can carry the same remark, but has its own "payment:{id}" voucher.
    PaymentHistory initialPaymentOf(Transaction tx) {
        tx.paymentHistory?.find {
            it.remarks == INITIAL_PAYMENT_REMARK && it.paymentMode != PaymentMode.ADVANCE &&
                (it.id == null || journalEntryRepository.findBySourceRef("payment:${it.id}" as String).isEmpty())
        }
    }

    private void deleteJournalForTransaction(Long txId) {
        def main        = journalEntryRepository.findBySourceRef("transaction:${txId}" as String)
        def inventoryIn = journalEntryRepository.findBySourceRef("inventoryIn:${txId}" as String)
        def advance     = journalEntryRepository.findBySourceRef("advance:${txId}" as String)
        if (!main.isEmpty())        journalEntryRepository.deleteAll(main)
        if (!inventoryIn.isEmpty()) journalEntryRepository.deleteAll(inventoryIn)
        if (!advance.isEmpty())     journalEntryRepository.deleteAll(advance)
    }

    // The initial payment's bank/cash leg sits inside the invoice voucher. COGS, stock-in and
    // advance entries are left alone (re-posting COGS would re-value it).
    void repostInvoiceVoucher(Transaction tx) {
        // An old payment dated in an open year is still deletable; a closed year's voucher is never rewritten.
        if (financialYearService.isClosed(tx.financialYear)) return
        def remaining = initialPaymentOf(tx)
        journalService.deleteBySourceRef("transaction:${tx.id}" as String)
        postMainVoucher(tx, remaining?.amount ?: 0.0G, remaining?.account)
    }
}
