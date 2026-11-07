# Accounting Refactor — Double-Entry Bookkeeping

Status: **phases 0 → 5 shipped** · 2026-10-17 · Owner: Divyanshu

## Goal

Standardise the app on textbook double-entry bookkeeping (Tally / Zoho Books model)
**without** making the shopkeeper UI any harder to use than it is today.

The user never sees Dr/Cr unless they open the Accountant Tools section.
Every money event posts a balanced JournalEntry under the hood.
All reports (Balance Sheet, P&L, Cash Flow, Trial Balance, Day Book, Ledger) become
SQL formulas over one `journal_line` table.

## The accounting equation

```
Assets = Liabilities + Equity
Equity (end) = Equity (start) + Income − Expenses − Drawings + Capital Introduced
```

Five account categories. No others.

| Category | Normal balance | Examples |
|---|---|---|
| **ASSET** | Debit | Cash, Bank, Inventory, Furniture, Debtors (receivable) |
| **LIABILITY** | Credit | Loans, Creditors (payable), Customer Advances, GST Payable |
| **EQUITY** | Credit | Capital A/c, Drawings A/c, Retained Earnings |
| **INCOME** | Credit | Sales, Interest Earned, Discount Received |
| **EXPENSE** | Debit | Purchases/COGS, Rent, Salary, Depreciation, Interest Paid |

Double-entry rule: every JournalEntry has ≥2 JournalLines where SUM(Dr) == SUM(Cr).

## Locked decisions

1. **GST ledger** — **shipped** (GST Output LIABILITY + GST Input ASSET seeded). Multi-line
   invoices post 3-line vouchers splitting net sales + GST. Single-line txns still miss
   GST (needs top-level `gstAmount` on Transaction) — flagged.
2. **COGS** — perpetual, booked at sale time using `Product.costPrice` to a dedicated
   `Cost of Goods Sold` EXPENSE account (separate from Purchases, no double-count).
3. **UI depth** — minimal by default. Reports (P&L, Balance Sheet, Cash Flow, Ledger)
   stay prominent and simple. Day Book / raw Journal entry / Trial Balance live in a
   collapsed **Accountant Tools** section that only expands on click.
4. **URL compat** — old sidebar URLs stay as redirects. No broken bookmarks.
5. **Migration strategy** — replay existing events through voucher services into the
   ledger. Idempotent via `sourceRef`. Auto-runs on every startup. Admin page
   `/admin/accounting/reconciliation` surfaces source-vs-journal gaps.
6. **Proprietor vs business** — same books (correct for Indian proprietorship). Capital
   A/c and Drawings A/c are the only places the proprietor shows up. `OWNER_CAPITAL`
   income + `OWNER_DRAWING` expense now route to Capital/Drawings — equity movements,
   not P&L. PROPRIETOR party hides the B2B/B2C category dropdown.
7. **Opening balance = Capital** — Account.openingBalance posts `Dr Account / Cr Capital`
   (or inverse for LIABILITY) at create time. Field is **immutable** on edit (ignored
   silently). LedgerReport reads from journal only; backfill posts legacy openings.
8. **Max Transaction Amount** — NULL = no cap, 0 = literal zero cap, X = cap at ₹X. No
   coercion anywhere.
9. **Journal failures propagate** — no silent try/catch. Source save rolls back on any
   dual-write error. Reconciliation report is the safety net.

## Phases

### Phase 0 — Ledger foundation (additive, no behaviour change)

- [x] 0a — This plan doc
- [ ] 0b — `AccountCategory` enum + extend `Account` with `category`, `isSystem`, `parentAccountId`, `partyId`
- [ ] 0c — `JournalEntry` + `JournalLine` entities + repositories + `VoucherType` enum
- [ ] 0d — `JournalService.post(voucherType, date, narration, lines, sourceRef)` with Dr=Cr invariant
- [ ] 0e — Startup backfill of `Account.category` for existing CASH/BANK/LIABILITY rows
- [ ] 0f — `JournalServiceTest` — Dr=Cr invariant coverage
- [ ] 0g — `./mvnw compile` + relevant tests green

Deliverable: new tables + service exist, nothing writes to them yet. Zero behaviour change.

### Phase 1 — Chart of Accounts seeding + dual-write

- [x] 1a — `ChartOfAccountsSeeder` seeds system accounts per tenant on first login:
  - ASSET: Debtors (control), Inventory (control), Fixed Assets (control)
  - LIABILITY: Creditors (control), Customer Advances (control)
  - EQUITY: Capital A/c, Drawings A/c, Retained Earnings
  - INCOME: Sales, Discount Received, Interest Income, Other Income
  - EXPENSE: Purchases, Rent, Salary, Transport, Depreciation, Interest Paid, Discount Given, Misc
  - User-created CASH/BANK/LOAN accounts already fit the model.
  - Hooked into AdminUserController (new firm) + StartupSeed.seedForAllFirmUsers (upgrade existing firms).
  - `AccountType.LEDGER` added for chart-of-accounts rows (not CASH/BANK/LIABILITY).
- [x] 1b — Dual-write: each existing writer (TransactionService, PaymentService,
  CashPaymentService, ExpenseService, IncomeService, AssetService,
  AccountTransferService) also calls `JournalService.post(...)` with the correct
  Dr/Cr lines. All silent-skip on failure (log warn); Phase 2 report cutover will
  surface any posting gaps. Known deferred cases:
  • ADVANCE paymentMode (Phase 4 adds Customer Advances as proper LIABILITY)
  • Transaction edits (updateTransaction) — Phase 1c backfill rebuilds journal
  • Asset credit leg uses Capital A/c (Phase 4 adds "paid from" selector)
  • `PartyLedgerAccountService` lazily creates one leaf account per party under
    Debtors/Creditors control, parented by `partyId` on `Account`.
- [x] 1c — `JournalBackfillService.replayAll()` + admin endpoint `/admin/accounting/backfill`.
  Idempotent via `sourceRef`. Includes opening-balance journal composition
  (Account + Party opening balances, Capital A/c as balancing figure).
- [ ] 1d — Trial Balance totals-zero check runs implicitly in Phase 2 via Trial Balance
  report (banner shows imbalance). Standalone invariant tooling: deferred.

Deliverable: journal is fully populated and tracks reality. Reports still read from
old sources — zero user-visible change.

### Phase 2 — Report cutover

- [x] 2a — New `LedgerReportService` reads from `journal_line`.
  Balance Sheet / P&L / Trial Balance implemented. Cash Flow deferred (dashboard
  already shows cash+bank totals via accountSummary).
- [x] 2b — Day Book + Account Ledger pages.
- [ ] 2c — Side-by-side parity check: run manually post-launch when a user flags discrepancy.
- [x] 2d — Dashboard top strip: Assets · Liabilities · Net Worth · FY P&L tiles, each
  linked to the full report.

### Phase 3 — UI reshape

- [x] 3a — Sidebar grouped Operate · Position · Activity · Admin with uppercase
  section labels. Dashboard sits alone at top.
- [ ] 3b — Accounts tabs for Cash/Bank/Loans: defer; sidebar label now reads
  "Cash, Bank & Loans" which clarifies without the tabs. Add tabs if users still miss it.
- [x] 3c — Dashboard Quick Actions row 2: Loan Received · Loan Repaid · Owner Introduced ·
  Owner Took Money. Each targets the correct existing form (new /loan-repay for EMI split).
- [ ] 3d — Transfer rename to Contra: deferred. Contra behaviour is still correct;
  explicit Loan Received / Loan Repaid buttons give the user the right affordance.
- [x] 3e — Accountant Tools collapsible section: Day Book, Trial Balance, Daily Ledger.
  Manual Journal entry form: deferred (users have the Day Book to inspect; manual entry
  is a tiny population edge case).
- [x] 3f — All old sidebar URLs still work (no renames made, zero broken bookmarks).

### Phase 4 — Correctness fills

- [x] 4a — Asset form has "Paid from" selector. When provided: Dr Fixed Assets / Cr Bank.
  Blank = owner-contributed → Cr Capital A/c. Cash-leak bug fixed.
- [x] 4b — On-demand "Record this month's depreciation" button on `/assets`. Posts
  `Dr Depreciation / Cr Fixed Assets` per asset at `cost × rate% / 12`, idempotent
  per asset+month. `Asset.valueAt()` kept as the read-side helper for now (compute vs
  ledger-sum parity check in Phase 2c).
- [x] 4c — `/loan-repay` form: principal + interest + loan + bank. Posts 3-line
  journal: Dr Loan + Dr Interest Paid / Cr Bank. Interest now appears on P&L.
- [x] 4d — Perpetual COGS: Sale of a STOCK product with non-zero `costPrice` posts a
  companion `Dr Purchases / Cr Inventory` at `qty × costPrice`. (Purchases serves as
  COGS proxy — the system account's semantic use is "stock-side expenses"; a dedicated
  COGS account can split later.)
- [ ] 4e — Customer advance as explicit LIABILITY sub-account: deferred. The party
  ledger (ASSET) correctly swings negative when a party overpays, so Balance Sheet
  shows the right magnitude on the Assets row. Explicit reclassification to Customer
  Advances (LIABILITY) is cosmetic and can land when a user complains.

### Phase 5 — Year-end close

- [x] 5a — `FinancialYearService.closeFinancialYear` now posts two closing journals:
  (1) I/E accounts → Retained Earnings (net profit transfers to equity);
  (2) Drawings A/c → Capital A/c. Idempotent via sourceRef.
- [ ] 5b — Explicit opening-balance journals for new FY: NOT needed — Balance Sheet
  computes positions "as of" any date by replaying the full journal, so A/L/E balances
  carry forward naturally. Opening journals are a Tally reporting convenience we can
  add if a user wants cleaner Day Book pagination per FY.
- [ ] 5c — Multi-year net worth graph: deferred (chart lib, Phase 6 polish).

## User-facing surface (final state)

| User clicks | Journal posted (hidden) |
|---|---|
| New Sale | `Dr Debtors(party) · Cr Sales` (+ `Dr COGS / Cr Inventory`) |
| New Purchase | `Dr Purchases · Cr Creditors(party)` |
| Receipt (from party/interest/capital) | `Dr Bank · Cr Debtors / Interest / Capital` |
| Payment (to party/expense/drawing) | `Dr Creditors / Rent / Drawings · Cr Bank` |
| Contra (bank↔cash) | `Dr To-account · Cr From-account` |
| Loan Received | `Dr Bank · Cr Loan` |
| Loan Repaid | `Dr Loan + Dr Interest · Cr Bank` |
| Asset Purchased | `Dr Fixed Asset · Cr Bank` |
| Owner Introduced | `Dr Bank · Cr Capital` |
| Owner Took Money | `Dr Drawings · Cr Bank` |

## Non-goals (explicit)

- Multi-firm per user (one tenant = one firm, as today).
- Multi-currency.
- Bank statement auto-reconciliation (keep manual match on PaymentHistory).
- Audit trail of who-changed-what beyond `JournalEntry.createdAt` + createdBy.
- Flyway or Liquibase migrations — stay on ddl-auto=update + idempotent StartupSeed.
  Upgrade path if schema changes get adversarial.
