# Double-entry journal ("dual-write") — code map, checked 2026-12-28 (04785c8)
Design intent: `docs/architecture/accounting-refactor.md` (may lag). Paths under `src/main/groovy/com/trading/app/`.
Every money event saves its business row AND a balanced `JournalEntry` (+ `JournalLine`s) in the same DB transaction.

## JournalService
- `post(VoucherType, LocalDate, narration, List<JournalLine>, voucherNumber?, sourceRef?, financialYear?)` — propagation REQUIRED (joins caller tx);
  calls `ChartOfAccountsSeeder.ensureSeededForCurrentTenant()` first, then `validate`, rounds lines to 2 dp, saves.
- `validate` throws `ValidationException`: null type/date, <2 lines, null account ("Line N: account is required."), negative, both/neither Dr+Cr, unbalanced.
- `debit(account, amt, memo?)` / `credit(...)` build lines; `deleteBySourceRef(ref)` deletes by exact `sourceRef`.
- Each voucher has a `sourceRef` naming its origin: `transaction:ID`, `cogs:ID`, `inventoryIn:ID`, `advance:txId`, `payment:paymentHistoryId`, `cashPayment:ID`,
  `accountOpening:ID`, `openingStock:productId`, `expense:ID`, `income:ID`, `accountTransfer:ID`, `loanRepay:loanId:<date>:<principal>:<interest>`, `loanReceive:loanId:<date>:<amount>`, `asset:ID`,
  `assetDep:ID:YYYY-MM`, `assetDispose:ID`, `fyClose:FY`, `fyDrawings:FY`.

## Chart of accounts (`ChartOfAccountsSeeder`, 27 system accounts, `isSystem=true`, `type=null`)
ASSET: Debtors (Receivables), Inventory, Fixed Assets, GST Input, Supplier Advances ·
LIABILITY: Creditors (Payables), Customer Advances, GST Output ·
EQUITY: Capital A/c, Drawings A/c, Retained Earnings, Opening Balance Equity ·
INCOME: Sales, Discount Received, Interest Income, Other Income, Gain on Sale of Assets ·
EXPENSE: Purchases, Cost of Goods Sold, Rent, Salary, Transport, Depreciation, Interest Paid, Discount Given, Misc Expenses, Loss on Sale of Assets.
Seeded at startup for every FIRM user (`seedForAllFirmUsers` via `StartupSeed`), when admin creates a firm, and lazily on each post. Idempotent by name.
Party ledgers: `PartyLedgerAccountService.getOrCreateForParty` makes a child account under Creditors (SUPPLIER) or Debtors (others) on first use.
User-made accounts: `AccountType` CASH/BANK/LIABILITY(loan)/LEDGER.

## Who posts what
| Event | Method | Dr | Cr |
|---|---|---|---|
| Sale | `TransactionService.postJournalForNewTransaction` | party ledger (unpaid) + bank/cash (paid at create) | Sales (net) + GST Output |
| Purchase | same | Purchases (net) + GST Input | party ledger (unpaid) + bank/cash (paid) |
| Stock purchase, extra | same (`inventoryIn:`) | Inventory (qty×rate) | Purchases |
| COGS on stock sale | same (`cogs:`) | Cost of Goods Sold (qty×avg price) | Inventory |
| Later payment on invoice | `PaymentService.postJournalForAdditionalPayment` (payment date; FY label of that date) | SALE: bank/cash · PURCHASE: party | SALE: party · PURCHASE: bank/cash |
| Advance applied to invoice | `AdvanceService.postAdvanceApplicationJournal` (dated when applied) | SALE: received-side account · PURCHASE: party | SALE: party · PURCHASE: given-side account |
| Party-level cash payment (cash form, reconciliation adjustment) | `CashPaymentService.postJournalForCashPayment` (settled/fresh split from `createCashPaymentWithAdvanceUpdate`) | RECEIVED: bank/cash · PAID: received-side (settled) + given-side (fresh) | RECEIVED: given-side (settled) + received-side (fresh) · PAID: bank/cash |
| Party opening balance (mode OPENING) | same, from `PartyService.createOpeningAdvance` | RECEIVED: Opening Balance Equity · PAID: given-side | RECEIVED: received-side · PAID: Opening Balance Equity |
| Account opening balance | `AccountService.postOpeningCapitalJournal` | CASH/BANK: account · LIABILITY: Opening Balance Equity | CASH/BANK: Capital · LIABILITY: loan |
| Opening stock | `InventoryService.postOpeningStockJournal` | Inventory | Capital |
| Expense / drawings | `ExpenseService.postJournalForExpense` | category ledger / Drawings A/c | paying account |
| Income / capital introduced | `IncomeService.postJournalForIncome` | receiving account | Interest/Other Income / Capital |
| Account transfer (CONTRA) | `AccountTransferService.postJournalForTransfer` (CASH/BANK only; LIABILITY rejected) | to-account | from-account |
| Loan EMI / repayment | `LoanRepaymentController.submit` (journal only, no business row) | loan (principal) + Interest Paid | bank |
| Loan received / drawdown (RECEIPT) | `LoanReceiptController.submit` (journal only, no business row) | bank | loan |
| Asset buy / depreciation / disposal | `AssetService.postJournalForAssetCreate` / `recordDepreciationForCurrentMonth` (POST `/assets/record-depreciation`, manual) / `dispose` | Fixed Assets / Depreciation / bank + Loss | paid-from (else Capital) / Fixed Assets / Fixed Assets + Gain |
| Year-end close | `FinancialYearService.postClosingJournals` | Income accounts (+Capital if loss); Capital for drawings | Expense accounts (+Capital if profit); Drawings |

Received-side / given-side account = `PartyLedgerAccountService.advanceBalanceAccount(party, receivedSide)`: SUPPLIER received → own ledger, BUYER given → own ledger, else Customer / Supplier Advances.

## Edit / delete
- Transaction edit: `deleteJournalForTransaction` removes `transaction:`, `cogs:`, `inventoryIn:`, `advance:` (errors only logged), then re-posts; a failed delete now throws and rolls the edit back (A2). No transaction delete exists.
- Payment delete: deletes `payment:ID` (+ advance journal if ADVANCE). Deleting the initial payment re-posts only the `transaction:ID` voucher without its leg (`TransactionService.repostInvoiceVoucher`; skipped in a closed FY).
- Expense / income delete: delete their `expense:`/`income:` voucher. Asset edit re-posts with the original paid-from account; asset delete removes `asset:`, `assetDispose:` and `assetDep:*`.
- Product edit of opening stock/rate re-posts `openingStock:ID` with its original date; product delete removes it; both skip a voucher dated in a closed FY.
- Account opening edit re-posts only while account unused. `AccountService.computeBalance` (Accounts page, dashboard) adds journal-only movements `loanRepay:`, `loanReceive:`, `asset:`, `assetDispose:` (F4). No edit/delete for cash payments or transfers.

## Reports
- From journal (`LedgerReportService` via `JournalLineRepository.sumSignedBalance`/`findForAccount`): `/balance-sheet`, `/pnl`, `/trial-balance`, `/day-book`, `/account-ledger/{id}`, FY close, account balances, capital on party page.
- From business tables: `ReportService` (`/reports`, daily ledger, dashboard) and `AccountingReportService` — called by `ReportController` (`/reports`), so the `@Disabled` reason in `AccountingReportServiceTest` ("no production caller") is wrong. `/reports` shows both kinds side by side and they can disagree.

## Repair tools
- `JournalBackfillService.replayAll` — runs at every startup and POST `/admin/accounting/backfill` (ADMIN); posts only missing `sourceRef`s; logs party drift.
  Each firm's replay runs in one transaction (TransactionTemplate). Replays `payment:` (`JournalPaymentReplayService`) and the initial-payment leg of sale/purchase; does not replay `cogs:`, `assetDispose:`, `assetDep:`.
  `replayCashPayments` uses the advance mapping; it cannot tell a historic refund from a new advance, so every replayed PAID goes to Supplier Advances.
- `JournalReconciliationService.report` — GET `/admin/accounting/reconciliation`; compares row counts and, since 04785c8, amounts.

## Gaps found by code reading (not yet proven by a test; see open-issues.md)
1. Silent skips (no error/log): COGS when no avg price/account; stock-in without Inventory account; account opening without Capital/OBE; opening stock; depreciation without chart; extra payment without account.
2. FIXED 2026-12-24 (c9b196a): cash-form/opening payments now post to Customer/Supplier Advances (`AdvanceJournalTest`). Rows already in a DB keep the old party-ledger/Capital posting until re-posted (backfill skips posted refs).
3. FIXED (04785c8): deleting an initial payment re-posts `transaction:ID` without its leg (not in a closed FY).
4. Opening balance is still modelled as an advance (owner's form: "Opening Advance Type"); journal now matches that. Opening AR/AP as dues is a separate design question.
5. Single-line GST leg: FIXED (6f25d02) — GST is computed by `Transaction.applyProductGst` and posted to the GST ledger; `GstAndPaymentDateTest` covers it.
6. FIXED (04785c8): backfill replay per firm runs in a real transaction (TransactionTemplate).
