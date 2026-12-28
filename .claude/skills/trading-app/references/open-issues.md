# Open issues and owner decisions (checked 2026-12-28 against 04785c8; refresh before acting)
Source of the owner's decisions: `docs/archive/2026-issue-inputs/read.txt`. Outside review: `docs/archive/2026-issue-inputs/suggest.txt`. Same list for readers: `docs/issues/index.html` (change both together).
Status: DONE / PARTIAL / OPEN / WONTFIX (owner decided). Proof: PROVEN = reproduced by a test; code-reading = not run.
Paths are under `src/main/groovy/com/trading/app/`; `templates/` is under `src/main/resources/`.
IDs: `#nn` owner list (read.txt), `A`/`SG` suggest.txt, `F` bug sweep 2026-12-26, `JM` journal.md, `L46`/`OI`/`G` earlier notes, `NEW` found 2026-12-26 / 2026-12-28.
Fix run 2026-12-28 (commit 04785c8): details, tests and verifier notes in `.claude/runs/2026-12-28-fix-all/` (local). Its tests were not committed (owner, 2026-12-28); they are in `patches/final-tests-only.patch` there.
Owner, 2026-12-28: existing data in `./data` is not needed; schema changes are allowed. Flyway migrations added the same day (see architecture.md).

## Security & data
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| F1b | OPEN | The by-id firm check (F1 fix) covers `findById`/`deleteById` only; `getReferenceById`, lazy association loads and saving a detached entity with a client-sent id are not covered. None shown reachable. Tenancy: human review. | repository/TenantAwareRepository.groovy | Low | code-reading |
| NEW5 | OPEN | Firm import remaps party and parent ids on accounts, but not `FIRM_SETTINGS.DEFAULT_BANK_ACCOUNT_ID`, so a restored firm's default bank can point to a stale id. | service/DataPortabilityService.groovy (FK map ~:434) | Low | code-reading |

## Accounting bugs
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| F8b | OPEN | Asset entries have no financial-year lock (rest of F8 fixed). Locking on the acquired year would block edits that work today: owner to decide. | service/AssetService.groovy | Medium | code-reading |
| NEW4 | OPEN | Asset edit form shows Acquired on blank (locale date format), so it must be re-entered on every edit. disposedOn got ISO format in 04785c8; acquiredOn did not. | templates/asset-form.html:21; entity/Asset.groovy | Low | code-reading |
| NEW6 | OPEN | The initial payment is found by its remark text "Initial payment" (live re-post and backfill). A later payment typed with the same remark is excluded only when it already has its own `payment:<id>` voucher. | service/TransactionService.groovy (INITIAL_PAYMENT_REMARK); service/JournalBackfillService.groovy | Low | code-reading |
| #10 | PARTIAL | The cross-firm backup leak is fixed (48a6e3a). Still missing: no screen sets a backup schedule or runs "Backup now" at all (no template posts to /admin/schedule or /admin/backup-now; the form was removed in b20b3f4), so scheduled backups run only if backupFrequency is already set in the DB; a firm cannot set its own schedule; there is no time of day. | controller/AdminController.groovy:105-111; controller/SettingsController.groovy:66-110; entity/FirmSettings.groovy:35 | Medium | code-reading |
| JM1 | PARTIAL | Some journal legs are skipped with no error: cost of goods when there is no average price, stock-in when the Inventory account is missing. Other skips listed in journal.md are not checked. Needs the owner's cost rule. | service/TransactionService.groovy | Medium | code-reading |
| JM58 | PARTIAL | The backfill now rebuilds payment vouchers (04785c8). It still does not rebuild cost-of-goods, asset-disposal or depreciation vouchers: the history they need is not stored. | service/JournalBackfillService.groovy | Low | code-reading |
| JM59 | OPEN | The backfill posts every cash payment to the advance accounts, including historic refunds. Needs a stored split or a date-order replay; low value while there is no old data. | service/JournalBackfillService.groovy | Low | code-reading |
| A3 | PARTIAL | Purchase and cost of goods: cost is skipped when the average price is 0, stock-in ignores the discount, and only single-line bills are handled. | service/TransactionService.groovy | Medium | code-reading |
| A4 | PARTIAL | Deleting an initial payment now re-posts the invoice voucher (G41). Still no delete for transactions, cash payments or transfers (new feature). | controller/TransactionPaymentController.groovy | Low | code-reading |
| A5 | PARTIAL | GST is in the ledger for sales and purchases only; expenses carry no GST and no GST payment to the government was found. | service/TransactionService.groovy; service/ExpenseService.groovy (no GST field) | Medium | code-reading |
| G40 | PARTIAL | Duplicated logic left: invoice lines do their own GST maths; active-account filter differs; party ledger looked up by loading all accounts. | entity/ledger/InvoiceLineItem.groovy:102-103; service/AccountingReportService.groovy; service/PartyLedgerAccountService.groovy:62; service/JournalBackfillService.groovy | Low | code-reading |
| L46d | OPEN | Bulk import in UPDATE mode never re-posts the journal. No caller exists, and TransactionImportDTO has no invoiceNumber/remarks; left as is. | service/BulkImportService.groovy:235-248 | Low | code-reading |

## Owner decisions needed
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| L46a | OPEN | A cash receipt does not settle open invoice dues; it becomes an advance. | service/CashPaymentService.groovy:95-110 | Medium | code-reading |
| L46b | OPEN | A BOTH-type party's opening dues sit in Supplier Advances. | service/PartyLedgerAccountService.groovy:101-102 | Medium | code-reading |
| L46c | OPEN | There are no credit or debit notes. | src/main (nothing found) | Medium | code-reading |
| L46e | OPEN | PROPRIETOR cash payments go to the advance accounts. | service/PartyLedgerAccountService.groovy:95-96 | Low | code-reading |
| L46g | OPEN | The transaction create form has no date field; the date is always today. | controller/TransactionController.groovy:140 | Medium | code-reading |
| #08b | OPEN | createAdjustmentEntry has no screen or caller, handles purchases only and posts no journal. | service/FinancialYearService.groovy:190-231 | Low | code-reading |
| #09 | OPEN | An account that is in use cannot be deactivated, while the confirm text says existing bills stay as they are. | service/AccountService.groovy; templates/accounts.html:129 | Medium | code-reading |
| #15 | OPEN | TransactionStatus has a single value; its use case is still to be explained to the owner. | entity/ledger/TransactionStatus.groovy:4 | Low | code-reading |
| SG65 | OPEN | Multi-line bill import saves only the first line (a message says so). | controller/BillImportController.groovy:253 | Medium | code-reading |
| SG67 | OPEN | Backups do not include attachment files. | entity/Document.groovy:35; service/DataPortabilityService.groovy (never reads storagePath) | Medium | code-reading |

## Housekeeping
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| OI42 | OPEN | Baseline test errors: AtomicDualWriteAuditTest (3) and IntensiveBusinessLogicTest (1). A test-only fix for Intensive is in the 2026-12-28 tests patch (not committed). AtomicDualWriteAuditTest, once its setup runs, fails because its expected values do not match the app's design (GST-inclusive amounts, per-party ledger, natural-side signs): owner to pick rewrite / disable / leave. | src/test/groovy/com/trading/app/AtomicDualWriteAuditTest.groovy; IntensiveBusinessLogicTest.groovy | Low | PROVEN |
| OI45 | OPEN | No screen records asset depreciation: no template posts to /assets/record-depreciation, so depreciation never reaches the books from the UI. | controller/AssetController.groovy:73 | Medium | code-reading |
| OI46 | OPEN | Validation gaps: payment amount has no maximum; validatePhone and validateStringMinLength have no caller (no backend phone check); no validator tests. | util/InputValidator.groovy; docs/VALIDATION_MASTER_PLAN.md | Low | code-reading |
| G40-JS | OPEN | Form validation JavaScript is copied between the create and edit transaction forms. | templates/transaction-form.html; templates/transaction-edit-form.html | Low | code-reading |
| NEW7 | OPEN | Files over the 500-line rule: TransactionService (651), DataPortabilityService (767 after the Flyway change), JournalBackfillService (587). | service/ | Low | code-reading |
| NEW8 | OPEN | Flyway 9.22.3 logs that H2 2.2.224 is newer than it has tested; it works (fresh and existing DB start checked 2026-12-28). Recheck on a Spring Boot upgrade. | pom.xml | Low | code-reading |

## Fixed
| ID | Status | What | Commit |
|---|---|---|---|
| F1 | DONE | Loading a record by id (findById/deleteById) of another firm returns "not found" (residual: F1b) | 04785c8 |
| F2 | DONE | Firm backup and restore cover all 19 firm tables; old 11-CSV bundles still import | 04785c8 |
| F3 | DONE | Admin can delete a firm that has vouchers (also removes its journals, assets, income) | 04785c8 |
| OI44 | DONE | Stale TARGET_TRANSACTION_ID removed from the import FK map | 04785c8 |
| #04 | DONE | Party form keeps the real opening amount after a validation error | 04785c8 |
| F6 | DONE | Disposal only through Dispose; edit/create refuse a disposal date | 04785c8 |
| F8 | DONE | Asset edit keeps the original paid-from account; loan accounts refused as paid-from (FY lock: F8b) | 04785c8 |
| JM49 | DONE | Deleting an asset removes its depreciation vouchers | 04785c8 |
| F7 | DONE | Changing only the initial payment's account moves the payment record too | 04785c8 |
| G41 | DONE | Deleting an initial payment re-posts the invoice voucher without its leg (not in a closed year) | 04785c8 |
| A2 | DONE | A failed delete of an old voucher rolls the edit back | 04785c8 |
| NEW3 | DONE | Edit error no longer points to a transaction delete | 04785c8 |
| OI39 | DONE | Cap comments: null = no cap, 0 = zero cap | 04785c8 |
| JM6 | DONE | Backfill runs per firm in one real transaction | 04785c8 |
| JM60 / SG89 | DONE | Journal reconciliation compares amounts too; error rows render | 04785c8 |
| F4 | DONE | Accounts page and dashboard balances include loan EMI and asset vouchers | 04785c8 |
| OI36 | DONE | A new account gets its category at creation (same mapping as StartupSeed) | 04785c8 |
| F5 | DONE | Opening-stock edit re-posts the voucher (original date; never in a closed year); product delete removes it | 04785c8 |
| SG62 | DONE | Bank auto-match no longer matches an unpaid invoice | 04785c8 |
| #07 | DONE | Not a bug: /reports shows old and journal figures side by side by design; its wrong cash/bank figure was F4 | 04785c8 |
| NEW1 | DONE | Close-year text says profit goes to Capital, as posted | 04785c8 |
| NEW2 | DONE | Dead SettlementService.settleParty removed | 04785c8 |
| OI37 | DONE | Reconciliation variance comment corrected | 04785c8 |
| #05 | DONE | Payment page banner says any payment mode is allowed | 04785c8 |
| OI43 | DONE | Unused InventoryRepository.findAllWithProducts removed | 04785c8 |
| #01 | DONE | Bill upload picks the wrong party | 5828391, 22915ea |
| #02 | DONE | Invoice number reused after delete (FY adjustment entry skips the counter) | 5e2d2a0 |
| #03 | DONE | Account transfers blocked for users (explanation to owner still owed) | 5e2d2a0 |
| #08 | DONE | Close financial year has a screen | c9b196a |
| #10 leak | DONE | A firm backup folder received every firm's data | 48a6e3a |
| #12 | DONE | Expense delete asks for confirmation (still a GET link) | 5e2d2a0 |
| #14 | DONE | Dead field PaymentHistory.targetTransaction removed | 5e2d2a0 |
| A1 | DONE | Opening balance journal sign (rows already in a database: not checked) | c9b196a |
| A6 | DONE | GST is part of the invoice amount and the single-line journal | 6f25d02 |
| G35 | DONE | Cash-form advance posting (new rows; old vouchers keep the old posting) | c9b196a |
| OI38 | DONE | A receipt first settles the advance we gave | 6f25d02 |
| SG64 | DONE | An invoice of a closed year can be collected | 6f25d02 |
| SG60 | DONE | Transfers are included in the cash balance; glossary formula updated 2026-12-26 | commit not traced |

## Owner decided, no change
| ID | Status | What |
|---|---|---|
| #06 | WONTFIX | Only one active cash account: intentional (`AccountService` enforces it) |
| #11 | WONTFIX | Edit cannot change party or type: expected |
| #13 | - | No ISSUE-13 text exists |
| JM4 | WONTFIX | Opening balance is modelled as an advance (owner's form design) |
| L46f | WONTFIX | Skipped by owner: B2B invoice block, CGST/SGST/IGST ledgers, round-off ledger, intra-state e-way bill |

## Owner decisions already given (read.txt and 2026-12-28)
- #01: one side of a bill is always ours; the fuzzy check only confirms; the top name is the seller.
- #02: keep a last-sequence counter; gaps are fine.
- #04: opening balance is not editable; show the real number.
- #05: only "no bill" for B2B; any payment mode is allowed.
- #07: do it only after a correctness check.
- #10: every configured firm gets backups on its own schedule.
- #15: get the use case first.
- 2026-12-28: fix bugs only on the broken path; existing data not needed; tests not committed; Flyway approved for migrations.

Each OPEN/PARTIAL item needs the owner's go-ahead before code changes.
Auth, tenancy and backup changes (F1b, NEW5, #10) need human review.
