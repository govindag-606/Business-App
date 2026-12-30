# Open issues (one-liner per row; refresh before acting)
Paths: `src/main/groovy/com/trading/app/` and `src/main/resources/templates/`. Status: OPEN / PARTIAL / DONE / WONTFIX.
Owner rule (2026-12-30): one line per row, no per-fix notes.

## OPEN / PARTIAL
| ID | What | Where |
|---|---|---|
| F1b | `getReferenceById` / detached-entity saves bypass the tenant check | repository/TenantAwareRepository.groovy |
| F8b | Asset edits have no FY lock | service/AssetService.groovy |
| NEW6 | Initial-payment backfill keyed off remark text | service/TransactionService.groovy, JournalBackfillService.groovy |
| #10 | No UI to set backup schedule or run "Backup now" | controller/AdminController.groovy, SettingsController.groovy |
| JM1 | Cost-of-goods and stock-in legs skipped silently | service/TransactionService.groovy |
| JM58 | Backfill cannot rebuild cogs / asset-disposal / depreciation (history not stored) | service/JournalBackfillService.groovy |
| JM59 | Backfill posts every cash payment to advances | service/JournalBackfillService.groovy |
| A3 | Purchase cogs skipped at 0 avg; stock-in ignores discount; single-line only | service/TransactionService.groovy |
| A4 | No delete for transactions / cash payments / transfers | controller/TransactionPaymentController.groovy |
| A5 | Expenses carry no GST; no GST-to-government flow | service/ExpenseService.groovy |
| L46a | Cash receipt becomes advance instead of settling open dues | service/CashPaymentService.groovy:95 |
| L46b | BOTH-party opening dues sit in Supplier Advances | service/PartyLedgerAccountService.groovy:101 |
| L46c | No credit/debit notes | (missing) |
| L46d | Bulk-import UPDATE never re-posts journal | service/BulkImportService.groovy:235 |
| L46e | PROPRIETOR cash payments go to advances | service/PartyLedgerAccountService.groovy:95 |
| #15 | `TransactionStatus` has one value; use case unknown | entity/ledger/TransactionStatus.groovy |
| SG65 | Multi-line bill import saves only first line | controller/BillImportController.groovy:253 |
| SG67 | Backups don't include attachment files | service/DataPortabilityService.groovy |
| OI42 | `AtomicDualWriteAuditTest` (3 err) + `IntensiveBusinessLogicTest` (1 err) baseline | src/test/groovy/com/trading/app/ |
| OI45 | No screen records asset depreciation | controller/AssetController.groovy:73 |
| OI46 | Payment amount has no max; no validator tests (unused `validatePhone`/`validateStringMinLength` deleted) | util/InputValidator.groovy |
| NEW7 | DataPortabilityService (767), TransactionService (651), BillTextParser (590), JournalBackfillService (587) > 500 lines | service/ |
| NEW-A | AccountTransfer: no edit/delete (date + FY guard fixed) | service/AccountTransferService.groovy |
| NEW-G | No GST remittance journal; GST Output + GST Input never cleared | (missing) |
| NEW-H | Opening Balance Equity never closed to Capital at FY close | service/FinancialYearService.groovy postClosingJournals |
| NEW-J | CashPayment has no edit / no delete | service/CashPaymentService.groovy |
| NEW-K | Expense / Income have no edit method | service/ExpenseService.groovy, IncomeService.groovy |
| NEW-L | Form templates bind entities directly: party-form, product-form, asset-form, income-form, firm-settings-form | templates/ |
| NEW-N | `backup.html` (BackupController) overlaps `data-admin.html` (AdminController) | templates/, controller/ |
| NEW-P | Report data split: `daily-ledger` + dashboard KPIs read legacy tables via ReportService; five ledger reports read journal_line | controller/DailyLedgerController.groovy, DashboardController.groovy |

## Fixed (recent)
| ID | What | Commit |
|---|---|---|
| NEW4 | Asset edit pre-fills Acquired on (ISO) | ad60b57 |
| NEW5 | Firm import remaps FIRM_SETTINGS.DEFAULT_BANK_ACCOUNT_ID | ad60b57 |
| G40 (line GST) | InvoiceLineItem uses GstCalculator.calculateGstAmount | ad60b57 |
| NEW-E | TB/BS no longer drop inactive accounts with history | a7e5290, ad59097 |
| NEW-M | Destructive delete endpoints flipped GET→POST (expenses, income, products, delete-payment) | a7e5290 |
| NEW-O | PartyController ModelAttribute consistent as `party` | a7e5290 |
| NEW-I (perf) | Party-ledger lookup uses indexed `findFirstByPartyId` | a7e5290 |
| NEW-I (race) | Flyway V2 adds unique index `ux_account_owner_party` on (owner_user_id, party_id) | f368f46 |
| NEW-A | AccountTransfer accepts `transferDate` param; FY-closed refused | f368f46 |
| NEW-B | AccountService.postOpeningCapitalJournal accepts `openingDate`; default = firm FY start | f368f46, ba5f609 |
| NEW-C | Loan EMI accepts `paymentDate`; deterministic sourceRef; duplicate detection | f368f46 |
| NEW-D | Asset dispose refuses closed FY | f368f46 |
| NEW-F | GST: inter-state supply = IGST (B2B or B2C), intra-state = CGST+SGST | f368f46 |
| NEW-R | Unused `application-prod.properties` deleted | f368f46, 974e3ba |
| F1/F2/F3/F4/F5/F6/F7/F8/A1/A2/A6/G35/G41/JM6/JM49/JM60/SG60/SG62/SG64/OI36/OI37/OI38/OI39/OI43/OI44/NEW1/NEW2/NEW3/#04/#05/#07/#10 leak | see git log | 04785c8, 48a6e3a, 6f25d02, c9b196a, 5e2d2a0, 5828391, 22915ea |
| DASH-OOM | Dashboard `/`: `countOverdueParties` no longer calls getTopDebtors(Integer.MAX_VALUE); OOM fixed | b1726c7 |
| LIMIT-CAP | PartyRankingService top-N capped at 1000 by construction | 4bb09fd |
| FORM-6 | 6 misleading form fields (payment-type disabled-select, truthful transactionDate, product rate hint, FY dummy input, stateCode always visible) | fb43b23 |
| CAT-DROP | Account-form Category dropdown dropped; server derives from type | e0eec08 |
| JS-3 | 3 pre-existing JS bugs (delete-user confirm, firm-settings state-code toggle, payment-form onsubmit stray `}`) | 9e463c3 |
| NEW8 | Flyway 9.22.3 → 10.22.0 (H2 2.x compatible); baseline 214/0/4/2 preserved | f1c8038 |
| L46g | Transaction create form already had transactionDate field (stale) | n/a |
| NEW-Q | 4 single-use exceptions collapsed to ValidationException (AdvanceBalance/BusinessRuleViolation/InvalidProduct/Reconciliation deleted) | 90f5a02 |
| #09 | Deactivate confirm text now honest ("Only works if no payments…reference it; otherwise refused") | b2643d0 |
| #08b | `createAdjustmentEntry` + its test deleted (no production caller, posted no journal) | 2fb1f6a |
| OI46 (unused) | validatePhone + validateStringMinLength deleted (no callers) | b2643d0 |
| G40 | Active-cash helper deduped in AccountService (06a74e6); remaining cross-service `findFirstByPartyId` is a one-liner, no wrapper warranted | n/a |
| G40-JS | Dead unrendered JS removed from transaction-edit-form (06a74e6); create/edit validators are not mechanical duplicates (different UX, error-list vs alert) | n/a |

## WONTFIX (owner)
#06 one active cash account · #11 edit can't change party/type · #13 no such issue · JM4 opening-balance-as-advance · L46f (B2B block, CGST/SGST/IGST ledgers, round-off, intra-state e-way bill)

## Owner rules in force
- Fix bugs only on the broken path; existing `./data` not needed; tests not committed; Flyway allowed.
- #01 top name on bill is seller; #02 keep last-seq counter, gaps OK; #04 opening balance not editable; #05 any payment mode OK for B2B; #10 every firm gets its own schedule.
- Auth/tenancy/backup changes (F1b, NEW5, #10) flag for human review.
