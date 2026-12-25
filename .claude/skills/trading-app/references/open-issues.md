# Open issues and owner decisions (checked 2026-12-24 against code; refresh before acting)
Source of the owner's decisions: `docs/issues/read.txt` (+ `docs/issues/index.html`). Outside review: `docs/issues/suggest.txt`.
Status: DONE / PARTIAL / OPEN / WONTFIX (owner decided). Evidence was read from code; nothing here was run unless it says so.

## Owner's issue list
| # | Issue | Owner decision | Status | Evidence / what is left |
|---|---|---|---|---|
| 01 | Bill upload picks wrong party | one side is always ours; fuzzy check only confirms; top name = seller | DONE | `BillTextParser.detectDirection`, party from the non-firm GSTIN; 011f899, 04fec5d |
| 02 | Invoice no. reused after delete | keep last-sequence counter; gaps OK | DONE | `InvoiceSequenceService` (locked counter per firm+FY), aef5522. FY adjustment txn skips the counter |
| 03 | Account transfers blocked for users | explain the feature | DONE (explanation owed) | ADMIN-only removed (aef5522). UI: "Transfer between my accounts" on `accounts.html` → POST `/transfers`; moves money between own cash/bank/loan accounts |
| 04 | Opening balance vanishes on edit | not editable; show real number | DONE | read-only in `party-form.html`; gap: validation-error re-render in `PartyController` doesn't pass the amount (shows blank) |
| 05 | B2B can't be paid in cash | only "no bill" for B2B; any payment mode allowed | PARTIAL | backend block removed (aef5522); `transaction-payment-form.html` banner still says "Cash payments are not allowed" |
| 06 | Only one cash account | intentional | WONTFIX | `AccountService` enforces one active CASH |
| 07 | Dashboard/Reports hide features | do it after a correctness check | DONE (wired), correctness not checked | `DashboardController`, `ReportController`; `/reports` mixes business-table and journal figures |
| 08 | Close FY has no UI | explain first; then 2026-12-24 "change it" | DONE (5847ff3) | Settings page button → POST `/settings/close-fy`; fixed: wrong package + amount in `createAdjustmentEntry`, FY end ignored firm FY start, bogus labels, cache shared across firms and never evicted. Open: adjustment entry has no UI, PURCHASE-only, no journal |
| 09 | Can't deactivate referenced account | "do we even have it?" | OPEN | "Hide" button → POST `/accounts/{id}/deactivate`; `AccountService.deactivateAccount` refuses if referenced; confirm text says "existing bills stay as-is" (contradiction) |
| 10 | Backup only for first firm | every configured firm on its own schedule | PARTIAL + SECURITY | scheduler loops all firms hourly (aef5522); no time-of-day setting. **Each `firm-{id}` folder receives `DataPortabilityService.exportCsvBundle` = raw `SELECT *` of every table (all firms + `app_user`) — cross-firm data/PII leak; needs owner review before fixing.** `listAutoBackups`/`resolveAutoBackup` read the root folder, not `firm-{id}` |
| 11 | Edit can't change party/type | expected | WONTFIX | `TransactionService` rejects both |
| 12 | Expense delete no confirm | add it | DONE | `expenses.html` confirm(); still a GET link |
| 13 | — | — | — | no ISSUE-13 text exists |
| 14 | `PaymentHistory.targetTransaction` dead | clean up | DONE | removed (aef5522) |
| 15 | `TransactionStatus` has one value | get use-case info first | OPEN (info) | only ACTIVE; REVERSED/CANCELLED dropped in 08f3cd7; read only as default, new-row check, CSV column |

## Accounting review (suggest.txt P0) vs code
| Point | State | Note |
|---|---|---|
| Opening balance booked as advance | journal sign FIXED 2026-12-24 (5847ff3, `AdvanceJournalTest`) | opening stays an advance by owner's design; journal now Customer/Supplier Advances. Existing DB rows need a re-post (owner approval) |
| Journal failure swallowed | mostly fixed (0775021) | still: `deleteJournalForTransaction` only logs; silent skips listed in journal.md |
| Purchase/COGS double count | fixed with gaps (37c7174, 787c2ed) | stock-in qty×rate ignores discount; COGS skipped when avg price 0; single-line only |
| Journal on edit/delete | mostly | no transaction or cash-payment delete endpoints; transfer/advance-reversal/settlement journals not checked |
| GST ledger | done for sale/purchase | GST on expenses, GST paid to govt, GST at FY close: not checked |
| Invoice total vs amount | not proven | edit path computes single-line amount without GST while multi-line includes it |

## Other gaps found while mapping (not run)
- Cash-form advance: FIXED 2026-12-24 for new rows; existing `cashPayment:*` vouchers in a DB still old-style until re-posted.
- New bank/cash/loan accounts get `category` only from `StartupSeed.backfillAccountCategory` at next restart; until then trial balance/balance sheet skip them.
- `PartyReconciliationService.adjustForReconciliation` doc says "positive = party owes us more", but positive → RECEIVED → we owe them more.
- RECEIVED from a party with `advanceGiven > 0` raises `advanceReceived` instead of reducing `advanceGiven` (supplier refund of our advance).
- `CashPaymentService` comment "0 = no cap" is stale: `Party.maxTransactionAmount` null = no cap, 0 = zero cap.
- Duplication: system-account lookups and FY date maths centralised 2026-12-24 (5aed875; see reusable-functions.md). Still open: JS validation copied between `transaction-form.html` and `transaction-edit-form.html` (both > 500 lines; merge needs a browser test, none installed); default FY start `LocalDate.now().withMonth(4).withDayOfMonth(1)` in FirmSettings, FirmSettingsService, SettingsController; GST maths inline in `TransactionController` (~L357, unrounded tax, so the printed grand total can differ by Rs 1 from rounded GST; owner decision) and `InvoiceLineItem.calculateLineAmounts`; party-ledger `findAll().find { it.partyId == }` in PartyLedgerAccountService and JournalBackfillService; active filter `it.active` vs `it.active != false` inconsistent in AccountingReportService.
- Deleting an initial payment leaves its bank leg in `transaction:ID` voucher (journal.md gap 3).
- Baseline test errors: build-test.md. `AccountingReportServiceTest` re-enabled 2026-12-24.
- `InventoryRepository.findAllWithProducts` defined, unused.

Each OPEN/PARTIAL item needs the owner's go-ahead before code changes; prove accounting gaps with a failing test first.
- 2026-12-25 real-world corrections (5aed875): GST central, payment date, FY fixed April + closed-year P&L + prior profit + close to Capital, party netting and ledger heads. Still open, owner to decide: (a) cash receipt does not settle open invoice dues (becomes an advance; real books credit the party on account); (b) BOTH party's opening dues sit in Supplier Advances; (c) credit/debit notes missing; (d) BulkImportService UPDATE mode never re-posts the journal (pre-existing); (e) PROPRIETOR cash payments still go to the advance accounts; (f) skipped by owner: B2B invoice block, CGST/SGST/IGST ledgers, round-off ledger, intra-state e-way bill; (g) transaction create form has no date field (always today); bill import keeps the bill date.
