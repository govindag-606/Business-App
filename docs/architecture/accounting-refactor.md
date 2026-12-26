# Accounting Refactor — Double-Entry Bookkeeping

Status: **phases 0 → 5 shipped** · updated 2026-12-26 to code at 48a6e3a · Owner: Divyanshu

Open gaps are listed in [../issues/index.html](../issues/index.html).

## Goal

Standardise the app on textbook double-entry bookkeeping (Tally / Zoho Books model)
**without** making the shopkeeper UI any harder to use than it is today.

The user never sees Dr/Cr unless they open the Accountant Tools section.
Every money event posts a balanced JournalEntry under the hood.
Balance Sheet, P&L, Trial Balance, Day Book and Account Ledger are computed over the
`journal_line` table. `/reports`, the daily ledger and the dashboard still read the
business tables too, so the two can disagree; there is no Cash Flow report.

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

1. **GST ledger** — **shipped** (GST Output LIABILITY + GST Input ASSET seeded). Sales and
   purchases post net value and GST as separate lines. Multi-line invoices use per-line
   `gstAmount`; single-line ones use `Transaction.gstAmount`, set by `Transaction.applyProductGst`.
2. **COGS** — perpetual, booked at sale time at the weighted-average inventory cost
   (`Inventory.averagePrice`) to a dedicated `Cost of Goods Sold` EXPENSE account.
3. **UI depth** — minimal by default. Reports (P&L, Balance Sheet)
   stay prominent and simple. Day Book / Trial Balance / Daily Ledger live in a
   collapsed **Accountant Tools** section that only expands on click.
4. **URL compat** — old sidebar URLs keep working. No broken bookmarks.
5. **Migration strategy** — replay existing events into the ledger
   (`JournalBackfillService`). Idempotent via `sourceRef`. Auto-runs on every startup.
   It does not replay every voucher type (e.g. `payment:`, `cogs:`). Admin page
   `/admin/accounting/reconciliation` compares source row counts with journal entries.
6. **Proprietor vs business** — same books (correct for Indian proprietorship). `OWNER_CAPITAL`
   income + `OWNER_DRAWING` expense route to Capital A/c / Drawings A/c — equity movements,
   not P&L. PROPRIETOR party hides the B2B/B2C category dropdown.
7. **Opening balances** —
   - Cash/bank account: `Dr Account / Cr Capital A/c`.
   - Loan account: `Dr Opening Balance Equity / Cr Loan`.
   - Party: posted through an `OPENING` cash payment against Opening Balance Equity.
   - Opening stock: `Dr Inventory / Cr Capital A/c`.

   An account's opening balance can be edited only while the account is unused (the voucher
   is then re-posted); after that a change is rejected with a validation error (`AccountService.groovy:167-170`). Ledger reports read from the journal only.
8. **Max Transaction Amount** — NULL = no cap, 0 = literal zero cap, X = cap at ₹X. No
   coercion anywhere.
9. **Journal failures propagate** — a failed `JournalService.post` rolls back the source save.
   Exceptions exist: some legs are silently skipped when an account or average price is
   missing, and a failed journal delete on transaction edit is only logged (see the issues page).

## Phases

### Phase 0 — Ledger foundation (additive, no behaviour change)

- [x] 0a — This plan doc
- [x] 0b — `AccountCategory` enum + extend `Account` with `category`, `isSystem`, `parentAccountId`, `partyId`
- [x] 0c — `JournalEntry` + `JournalLine` entities + repositories + `VoucherType` enum
- [x] 0d — `JournalService.post(...)` with Dr=Cr invariant
- [x] 0e — Startup backfill of `Account.category` for existing rows (`StartupSeed`)
- [x] 0f — `JournalServiceTest` — Dr=Cr invariant coverage
- [ ] 0g — `./mvnw compile` + tests green (not re-run for this update)

### Phase 1 — Chart of Accounts seeding + dual-write

- [x] 1a — `ChartOfAccountsSeeder` seeds 27 system accounts (`isSystem=true`, `type=NULL`) per firm:
  - ASSET: Debtors (Receivables), Inventory, Fixed Assets, GST Input, Supplier Advances
  - LIABILITY: Creditors (Payables), Customer Advances, GST Output
  - EQUITY: Capital A/c, Drawings A/c, Retained Earnings, Opening Balance Equity
  - INCOME: Sales, Discount Received, Interest Income, Other Income, Gain on Sale of Assets
  - EXPENSE: Purchases, Cost of Goods Sold, Rent, Salary, Transport, Depreciation,
    Interest Paid, Discount Given, Misc Expenses, Loss on Sale of Assets
  - User-created CASH/BANK/LIABILITY(loan) accounts already fit the model.
  - Runs when admin creates a firm, at startup for existing firms, and lazily before a post.
  - `AccountType.LEDGER` is deprecated; startup sets any such rows to NULL.
- [x] 1b — Dual-write: each writer (transactions, payments, advances, cash payments, expenses,
  income, assets, transfers, account and stock openings, loan repayment, FY close) calls
  `JournalService.post(...)` with the Dr/Cr lines. Voucher `sourceRef` prefixes:
  `transaction:`, `cogs:`, `inventoryIn:`, `advance:`, `payment:`, `cashPayment:`,
  `accountOpening:`, `openingStock:`, `expense:`, `income:`, `accountTransfer:`, `loanRepay:`,
  `asset:`, `assetDep:`, `assetDispose:`, `fyClose:`, `fyDrawings:`.
  - Editing a transaction deletes its vouchers and re-posts them.
  - `PartyLedgerAccountService` lazily creates one leaf account per party: under Creditors
    for a SUPPLIER, under Debtors for other party types (`partyId` on `Account`).
- [x] 1c — `JournalBackfillService.replayAll()` + admin endpoint `/admin/accounting/backfill`.
  Idempotent via `sourceRef`. Includes account openings and a legacy `Party.openingBalance`
  voucher (`openingBalances`, balanced against Capital A/c).
- [x] 1d — Trial Balance page shows a banner when debits and credits differ. A standalone
  invariant tool is deferred.

### Phase 2 — Report cutover

- [x] 2a — `LedgerReportService` reads from `journal_line`: Balance Sheet, P&L, Trial Balance.
  P&L leaves out `fyClose:` vouchers. The Balance Sheet adds profit not yet closed to equity:
  `currentPeriodProfit` (this FY) and `priorPeriodProfit` (earlier unclosed years).
  Cash Flow is deferred.
- [x] 2b — Day Book + Account Ledger pages.
- [ ] 2c — Side-by-side parity check: run manually when a user flags a discrepancy.
- [x] 2d — Dashboard top strip tiles linked to the Balance Sheet and P&L.

### Phase 3 — UI reshape

- [x] 3a — Sidebar grouped Operate · Position · Activity · Admin with uppercase
  section labels. Dashboard sits alone at top.
- [ ] 3b — Accounts tabs for Cash/Bank/Loans: deferred; the sidebar label reads
  "Cash, Bank & Loans".
- [x] 3c — Dashboard Quick Actions row 2: Loan Received · Loan Repaid · Owner Introduced ·
  Owner Took Money (`/loan-repay` handles the EMI split).
- [ ] 3d — Transfer rename to Contra: deferred.
- [x] 3e — Accountant Tools collapsible section: Day Book, Trial Balance, Daily Ledger.
  Manual Journal entry form: deferred.
- [x] 3f — All old sidebar URLs still work.

### Phase 4 — Correctness fills

- [x] 4a — Asset form has a "Paid from" selector. When chosen: Dr Fixed Assets / Cr that account.
  Blank = owner-contributed → Cr Capital A/c. Editing an asset re-posts against Capital A/c.
- [ ] 4b — Depreciation: `POST /assets/record-depreciation` posts
  `Dr Depreciation / Cr Fixed Assets` per asset at `cost × rate% / 12`, idempotent per
  asset+month. No template has a button that calls it (checked 2026-12-26).
- [x] 4c — `/loan-repay` form: principal + interest + loan + bank. Posts
  Dr Loan + Dr Interest Paid / Cr Bank (journal only, no business row).
- [x] 4d — Perpetual inventory: a STOCK sale posts `Dr Cost of Goods Sold / Cr Inventory` at
  `qty × Inventory.averagePrice`; a STOCK purchase also posts `Dr Inventory / Cr Purchases`
  at `qty × rate`. Both use the single product/quantity fields, not line items.
- [x] 4e — Advances: the fixed account for each side of a party's balance comes from
  `PartyLedgerAccountService.advanceBalanceAccount`. Advance received: SUPPLIER → own ledger,
  others → Customer Advances. Advance given: BUYER → own ledger, others → Supplier Advances.
  Cash payments, opening balances, advance application and backfill all use it. Party
  ledgers are not re-classified on the Balance Sheet when their balance changes sign.

### Phase 5 — Year-end close

- [x] 5a — `FinancialYearService.closeFinancialYear` (FIRM user, only after the year has ended)
  locks the year's rows and posts two closing journals:
  (1) Income/Expense accounts → **Capital A/c** (`fyClose:FY`; Retained Earnings is not used);
  (2) Drawings A/c → Capital A/c (`fyDrawings:FY`).
- [ ] 5b — Explicit opening-balance journals for a new FY: NOT needed — the Balance Sheet
  computes positions "as of" any date by replaying the full journal.
- [ ] 5c — Multi-year net worth graph: deferred.

## User-facing surface (final state)

| User clicks | Journal posted (hidden) |
|---|---|
| New Sale | `Dr Debtors(party) / Bank (paid) · Cr Sales + GST Output` (+ `Dr COGS · Cr Inventory` for stock) |
| New Purchase | `Dr Purchases + GST Input · Cr Creditors(party) / Bank (paid)` (+ `Dr Inventory · Cr Purchases` for stock) |
| Payment on an invoice | Sale: `Dr Bank · Cr party` · Purchase: `Dr party · Cr Bank` |
| Cash payment received from party | `Dr Bank · Cr party ledger / advance accounts` (Phase 4e) |
| Cash payment made to party | `Dr party ledger / advance accounts · Cr Bank` |
| Income (interest, capital) | `Dr Bank · Cr Interest / Other Income / Capital` |
| Expense / Owner Took Money | `Dr Expense ledger / Drawings · Cr Bank` |
| Contra (bank↔cash), Loan Received | `Dr To-account · Cr From-account` |
| Loan Repaid | `Dr Loan + Dr Interest · Cr Bank` |
| Asset Purchased | `Dr Fixed Assets · Cr paid-from account (else Capital)` |

## Non-goals (explicit)

- Multi-firm per user (one tenant = one firm, as today).
- Multi-currency.
- Fully automatic bank reconciliation (a statement import page exists at `/reconciliation/import`).
- Audit trail of who changed what beyond `JournalEntry.createdAt` (the `createdBy` field is not set).
- Flyway or Liquibase migrations. Default is `ddl-auto=update` + idempotent `StartupSeed`;
  the prod profile uses `ddl-auto=validate`, so schema changes need handling there.
