# Owner decisions — 2026-12-30 bug-bash session

Captured once, applied across the codebase. If you change your mind,
update this file and the matching code together.

## Delete / Edit policy (A4, NEW-A, NEW-J, NEW-K, F8b)
- Delete is permanent **and** auto-posts a reversal journal with **today's date**.
- Edits that change amount/party/account: same rule — reversal + new posting, both today-dated.
- Closed-FY entries: delete/edit buttons **remain visible** but refuse on click with
  "Cannot change — in a closed FY. Pass an adjustment in the current FY."
- Applies to: Cash Payments, Account Transfers, Expenses, Income.
- Changed 2027-01-01 (NEW11): a corrected bill, machine or loan entry is corrected on **its own date**. A deleted loan entry is reversed today.
- Buttons a role may never use are hidden (NEW13); only the closed-year ones stay visible.

## Approved 2027-01-01 ("do all of it as you recommend")
- NEW9: a note carries its share of the bill's GST and round-off; returned quantity goes back to stock. Accountant still to confirm.
- NEW10: a bill is cancelled, never deleted: number stays, entries reversed on the bill's date, payments must be deleted first.
- NEW12: GST Input under "Duties & Taxes" (Tally). NEW21: copies for recipient, transporter, supplier.
- NEW14: a sale is a whole number of rupees in the books too; the paise go to "Round Off". A purchase keeps the supplier's figure.
- NEW23: closing a year also locks every year before it.

## Payment routing (L46a, L46b, L46e → WONTFIX)
- Current behaviour kept: cash receipts **always to advance**, you settle bills by hand.
- No auto-apply to oldest open bill.

## Expense GST (A5, NEW-G → WONTFIX)
- Expenses carry **no** GST. No ITC tracking. No GST remittance flow.

## Stock / COGS (JM1, A3)
- First purchase and every purchase: **post straight to Stock A/c at net price (after discount)**.
- Stock-in value = quantity × rate − discountAmount.
- No "0 avg skip".

## FY close equity (NEW-H)
- At FY close, Opening Balance Equity → auto-closed into Capital A/c.

## Backfill (NEW6, JM58, JM59)
- JournalBackfillService **deleted**. Journal source = live posting paths only.
- JournalReconciliation report remains as a read-only drift check; "Re-run Backfill" button removed.

## Payment amount cap (OI46)
- Hard max on cash-payment amount: **₹1,00,00,000 (1 crore)**.
- Sanity guard against extra-zero typos.

## Credit / Debit Notes (L46c)
- Build CN/DN as a new transaction kind.
- Numbering: separate sequences, prefix `CN-`, `DN-`.
- Since 2027-01-01 it also carries GST, round-off and returned quantity (NEW9).
- **Must carry a reference to the original invoice** (originalTransactionId FK, nullable only for stand-alone adjustments).

## Depreciation screen (OI45 → WONTFIX)
- No monthly screen. CA passes one lump-sum journal at FY close.

## Bulk import (SG65, L46d)
- SG65: Save every line of a multi-line bill as its own purchase row (shared bill number).
- L46d: Bulk-import UPDATE must re-post the journal, same as manual edit.

## Backup (SG67, NEW-N)
- SG67: Backup ZIP **includes** uploaded attachment files alongside CSVs.
- NEW-N: Keep firm-user `backup.html` and admin `data-admin.html` separate — different audiences, not a dup.

## Report data (NEW-P)
- Unify dashboard + daily-ledger to read from `journal_line` like the other five reports.
- Larger refactor; do last.

## Form safety (NEW-L)
- party / product / asset / income / firm-settings forms get small DTOs instead of binding raw entities directly.

## Dead column (#15)
- Drop `TransactionStatus` column via Flyway migration.

## Owner-gated items (approved this session)
- F1b: close `getReferenceById` tenancy bypass.
- #10: build `/admin/backup-schedule` UI (daily/weekly + "Backup now"), per-firm.

## Big-file splits (NEW7, low priority)
- Split DataPortabilityService (767), TransactionService (651), BillTextParser (590), JournalBackfillService (deleted so this drops off).

## Tests (OI42)
- Drop incomplete/broken test files. Keep working ones.
- `AtomicDualWriteAuditTest.groovy` deleted (DTO-cast / tenant-id drift — API has moved on).
- `IntensiveBusinessLogicTest.testCreateTransactionWithInitialPaymentAtCreation` deleted (chart-seed depends on a flow no longer present).

## Reference-of-record
Entries in `open-issues.md` are kept in sync with this file. If they disagree, this file wins.
