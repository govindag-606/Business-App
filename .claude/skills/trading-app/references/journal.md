# Double-entry journal ("dual-write") — code map, checked 2027-01-01 (d265db8)
Design intent: `docs/archive/2026-architecture/accounting-refactor.md` (may lag). Paths under `src/main/groovy/com/trading/app/`.
Every money event saves its business row AND a balanced `JournalEntry` (+ `JournalLine`s) in the same DB transaction.

## JournalService
- `post(VoucherType, LocalDate, narration, List<JournalLine>, voucherNumber?, sourceRef?, financialYear?)` — propagation REQUIRED (joins caller tx);
  calls `ChartOfAccountsSeeder.ensureSeededForCurrentTenant()` first, then `validate`, rounds lines to 2 dp, saves.
- `validate` throws `ValidationException`: null type/date, <2 lines, null account ("Line N: account is required."), negative, both/neither Dr+Cr, unbalanced.
- `debit(account, amt, memo?)` / `credit(...)` build lines; `deleteBySourceRef(ref)` deletes by exact `sourceRef`.
- Each voucher has a `sourceRef` naming its origin: `transaction:ID`, `cogs:ID`, `inventoryIn:ID`, `advance:txId`, `payment:paymentHistoryId`, `cashPayment:ID`,
  `accountOpening:ID`, `openingStock:productId`, `expense:ID`, `income:ID`, `accountTransfer:ID`, `loanRepay:loanId:<date>:<principal>:<interest>`, `loanReceive:loanId:<date>:<amount>`, `asset:ID`,
  `assetDep:ID:YYYY-MM`, `assetDispose:ID`, `note:ID`, `stockReturn:noteId`, `reverse:entry:<voucher id>`, `fyClose:FY`, `fyDrawings:FY`, `fyOpeningEquity:FY`.

## Chart of accounts (`ChartOfAccountsSeeder`, 28 system accounts, `isSystem=true`, `type=null`)
ASSET: Debtors (Receivables), Inventory, Fixed Assets, GST Input, Supplier Advances ·
LIABILITY: Creditors (Payables), Customer Advances, GST Output ·
EQUITY: Capital A/c, Drawings A/c, Retained Earnings, Opening Balance Equity ·
INCOME: Sales, Discount Received, Interest Income, Other Income, Gain on Sale of Assets ·
EXPENSE: Purchases, Cost of Goods Sold, Rent, Salary, Transport, Depreciation, Interest Paid, Discount Given, Misc Expenses, Loss on Sale of Assets, Round Off (either side).
Seeded at startup for every FIRM user (`seedForAllFirmUsers` via `StartupSeed`), when admin creates a firm, and lazily on each post. Idempotent by name.
Party ledgers: `PartyLedgerAccountService.getOrCreateForParty` makes a child account under Creditors (SUPPLIER) or Debtors (others) on first use.
User-made accounts: `AccountType` CASH/BANK/LIABILITY(loan)/LEDGER.

## Who posts what
| Event | Method | Dr | Cr |
|---|---|---|---|
| Sale | `BillVoucherService.post` | party ledger (unpaid) + bank/cash (paid at create) | Sales (net) + GST Output ± Round Off |
| Purchase | same | Purchases (net) + GST Input | party ledger (unpaid) + bank/cash (paid) |
| Stock purchase, extra | same (`inventoryIn:`) | Inventory (qty×rate − discount, no GST) | Purchases |
| COGS on stock sale | `InventoryService.recalculate` (`cogs:`) | Cost of Goods Sold (moving weighted average) | Inventory |
| Credit note / debit note (voucher type CREDIT_NOTE / DEBIT_NOTE) | `CreditDebitNoteService` (`note:`) | CREDIT: Sales + GST Output ± Round Off · DEBIT: party | CREDIT: party · DEBIT: Purchases + GST Input |
| Goods returned with a note | `InventoryService.recalculate` (`stockReturn:`) | CREDIT: Inventory · DEBIT: Purchases | CREDIT: Cost of Goods Sold · DEBIT: Inventory |
| Bill cancelled | `BillCancellationService.cancel` | reversal of `transaction:`, `inventoryIn:`, `cogs:` on the bill's own date | |
| Later payment on invoice | `PaymentService.postJournalForAdditionalPayment` (payment date; FY label of that date) | SALE: bank/cash · PURCHASE: party | SALE: party · PURCHASE: bank/cash |
| Advance applied to invoice | `AdvanceService.postAdvanceApplicationJournal` (dated when applied) | SALE: received-side account · PURCHASE: party | SALE: party · PURCHASE: given-side account |
| Party-level cash payment (cash form, reconciliation adjustment) | `CashPaymentService.postJournalForCashPayment` (settled/fresh split from `createCashPaymentWithAdvanceUpdate`) | RECEIVED: bank/cash · PAID: received-side (settled) + given-side (fresh) | RECEIVED: given-side (settled) + received-side (fresh) · PAID: bank/cash |
| Party opening balance (mode OPENING) | same, from `PartyService.createOpeningAdvance` | RECEIVED: Opening Balance Equity · PAID: given-side | RECEIVED: received-side · PAID: Opening Balance Equity |
| Account opening balance | `AccountService.postOpeningCapitalJournal` | CASH/BANK: account · LIABILITY: Opening Balance Equity | CASH/BANK: Capital · LIABILITY: loan |
| Opening stock | `InventoryService.postOpeningStockJournal` | Inventory | Capital |
| Expense / drawings | `ExpenseService.postJournalForExpense` | category ledger / Drawings A/c | paying account |
| Income / capital introduced | `IncomeService.postJournalForIncome` | receiving account | Interest/Other Income / Capital |
| Account transfer (CONTRA) | `AccountTransferService.postJournalForTransfer` (CASH/BANK only; LIABILITY rejected) | to-account | from-account |
| Loan EMI / repayment | `LoanService.repay` (journal only, no business row) | loan (principal) + Interest Paid | bank |
| Loan received / drawdown (RECEIPT) | `LoanService.receive` (journal only, no business row) | bank | loan |
| Asset buy / depreciation / disposal | `AssetService.postJournalForAssetCreate` / `recordDepreciation` (POST `/assets/record-depreciation`, button on the Assets page; also every earlier month that is missing, dated at its end, the present one today; not in closed years) / `dispose` | Fixed Assets / Depreciation / bank + Loss | paid-from (else Capital) / Fixed Assets / Fixed Assets + Gain |
| Year-end close | `FinancialYearService.postClosingJournals` | Income accounts (+Capital if loss); Capital for drawings | Expense accounts (+Capital if profit); Drawings |

Received-side / given-side account = `PartyLedgerAccountService.advanceBalanceAccount(party, receivedSide)`: SUPPLIER received → own ledger, BUYER given → own ledger, else Customer / Supplier Advances.

## Edit / delete (2027-01-01)
- Bill edit: `transaction:`, `inventoryIn:` and `advance:` are deleted and re-posted on the bill's date; a failed delete rolls the edit back. A bill is never deleted, only cancelled.
- Loan entry: correct = reversal on the voucher's own date + new voucher; delete = reversal today (`LoanService`). Account balances skip a voucher once it is reversed (`JournalLineRepository` journal-only sums).
- Cost of goods: `InventoryService.recalculate` walks every purchase and sale of the product, oldest first, at the moving weighted average and changes only the `cogs:` vouchers whose amount or date differ. Sales of a closed year keep their cost; a new bill or an edit that would change it is refused.
- Expense / income edit (`JournalService.correct`): money, kind or account = reversal + new voucher, both today; date = the record's own voucher moves (never one that lies in a closed year); wording = narration only.
- Expense, income, transfer, receipt delete: reversal dated today, `reverse:entry:<voucher id>` (`JournalService.reverseBySourceRef`).
- Payment delete: deletes `payment:ID` (+ `advance:` if ADVANCE). Deleting the payment made at billing re-posts only `transaction:ID` without that leg.
- Asset edit re-posts with the original paid-from account; asset delete removes `asset:`, `assetDispose:`, `assetDep:*`.
- Opening stock and account openings re-post on their original date; refused when that date is in a closed year (`JournalService.requireOpenYear`).

## Year close
- `FinancialYearService.closeFinancialYear` stamps `closed_at` on bills, expenses, income and every voucher dated in the year, so a year with only receipts, transfers or assets locks too. A year with nothing in it is refused, and so is a year while an older one is open. Every year before the newest closed one counts as closed (`isClosed`).
- Years closed before 2027-01-01 are known by their closing voucher (`sourceRef` starts with `fy`).

## Reports
- From the journal: `LedgerReportService` (P&L, trial balance, day book, account ledger), `StatementService` (balance sheet, dues, money flow). Dashboard, Business Summary and daily ledger take their profit from there; `ReportService` still counts bills and day totals from the business tables.
- `util/LedgerGroup` is the one place that maps an account to its Tally group, balance-sheet head and owner words; `util/StatementCsv` writes the CSVs.
- `JournalReconciliationService.report` — GET `/admin/accounting/reconciliation`, read-only comparison of rows and vouchers. `JournalBackfillService` was deleted (NEW6).

## Gaps found by code reading (not yet proven by a test; see open-issues.md)
1. Silent skips (no error/log): stock-in without Inventory account; account opening without Capital/OBE; opening stock; depreciation without chart; extra payment without account.
2. FIXED 2026-12-24 (c9b196a): cash-form/opening payments now post to Customer/Supplier Advances (`AdvanceJournalTest`). Rows already in a DB keep the old party-ledger/Capital posting until re-posted.
3. FIXED (04785c8): deleting an initial payment re-posts `transaction:ID` without its leg (not in a closed FY).
4. Opening balance is still modelled as an advance (owner's form: "Opening Advance Type"); journal now matches that. Opening AR/AP as dues is a separate design question.
5. Single-line GST leg: FIXED (6f25d02) — GST is computed by `Transaction.applyProductGst` and posted to the GST ledger; `GstAndPaymentDateTest` covers it.
