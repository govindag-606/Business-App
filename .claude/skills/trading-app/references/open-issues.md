# Open issues and owner decisions (checked 2026-12-26 against 48a6e3a; refresh before acting)
Source of the owner's decisions: `docs/archive/2026-issue-inputs/read.txt`. Outside review: `docs/archive/2026-issue-inputs/suggest.txt`. Same list for readers: `docs/issues/index.html` (change both together).
Status: DONE / PARTIAL / OPEN / WONTFIX (owner decided). Proof: PROVEN = reproduced by a test; code-reading = not run.
Paths are under `src/main/groovy/com/trading/app/`; `templates/` is under `src/main/resources/`.
IDs: `#nn` owner list (read.txt), `A`/`SG` suggest.txt, `F` bug sweep 2026-12-26, `JM` journal.md, `L46`/`OI`/`G` earlier notes, `NEW` found 2026-12-26.

## Security & data
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| F1 | OPEN | Loading a record by id ignores the firm filter: one firm can open another firm's party and delete its expense (the expense voucher stays behind). Only these two routes were run. Tenancy change: needs human review. | service/ExpenseService.groovy:114; controller/PartyController.groovy:94 | High | PROVEN |
| F2 | OPEN | A firm backup leaves out 8 of the 19 firm tables, so restoring it fails, and the rollback after that failure fails too. Affects scheduled firm backups and /backup/download. | service/DataPortabilityService.groovy:431 | High | PROVEN |
| F3 | OPEN | Admin cannot delete a firm that has any voucher: the incomplete table list makes the delete fail on a foreign key and everything rolls back. | service/UserService.groovy:78-82 | Medium | PROVEN |

## Accounting bugs
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| F4 | OPEN | Accounts page and dashboard balances ignore loan EMIs and asset purchases, which are posted to the journal only. | service/AccountService.groovy:294-297 | Medium | PROVEN |
| F5 | OPEN | Editing a product's opening stock does not re-post the Inventory ledger; deleting the product leaves its voucher. | service/ProductService.groovy:72, :102 | Medium | PROVEN |
| F6 | OPEN | Editing an asset can mark it disposed without any disposal voucher. | service/AssetService.groovy:142; templates/asset-form.html:36 | Medium | PROVEN |
| F8 | OPEN | Editing an asset re-posts its journal with Capital A/c as the paying side, even if a bank paid for it; the paid-from account is not type-checked, and asset entries have no FY lock. | service/AssetService.groovy:149 (`postJournalForAssetCreate(saved, null)`), :66-67 | Medium | code-reading |
| F7 | OPEN | Changing only the account of an initial payment on edit leaves the payment record and the journal on different accounts. | service/TransactionService.groovy:452, :337 | Low-Medium | PROVEN |
| SG62 | OPEN | Bank reconciliation reports an unpaid invoice as matched when the bank amount equals the invoice amount. | service/ReconciliationService.groovy:160-162 | Medium | code-reading |
| #04 | PARTIAL | When the party edit form is shown again after a validation error, the opening amount is blank. Normal edit is correct. | controller/PartyController.groovy:106, :114; templates/party-form.html:175-176 | Low | code-reading |
| #07 | PARTIAL | Dashboard and Reports are wired, but their correctness is not checked; /reports mixes business-table and journal figures, which can disagree. | controller/ReportController.groovy:70-76; service/AccountingReportService.groovy:104 | Medium | code-reading |
| #10 | PARTIAL | The cross-firm backup leak is fixed (48a6e3a). Still missing: no screen sets a backup schedule or runs "Backup now" at all (no template posts to /admin/schedule or /admin/backup-now; the form was removed in b20b3f4), so scheduled backups run only if backupFrequency is already set in the DB; a firm cannot set its own schedule; there is no time of day. | controller/AdminController.groovy:105-111; controller/SettingsController.groovy:66-110; entity/FirmSettings.groovy:35 | Medium | code-reading |
| JM1 | PARTIAL | Some journal legs are skipped with no error: cost of goods when there is no average price, stock-in when the Inventory account is missing. Other skips listed in journal.md are not checked. | service/TransactionService.groovy:243, :272 | Medium | code-reading |
| JM6 | OPEN | The backfill's @Transactional is called from inside its own class, so it has no effect. | service/JournalBackfillService.groovy:132 (called at :111, :120) | Low | code-reading |
| JM49 | OPEN | Deleting an asset leaves its depreciation vouchers. | service/AssetService.groovy:157-158 | Medium | code-reading |
| JM58 | OPEN | The journal backfill does not rebuild payment, cost-of-goods, asset-disposal or depreciation vouchers. | service/JournalBackfillService.groovy:329-336 | Medium | code-reading |
| JM59 | OPEN | The backfill posts every cash payment to the advance accounts, including historic refunds. | service/JournalBackfillService.groovy:356-370 | Medium | code-reading |
| JM60 | OPEN | The journal reconciliation compares counts only, never amounts. | service/JournalReconciliationService.groovy:38-48 | Low | code-reading |
| SG89 | PARTIAL | No automated source-to-journal reconciliation; only the manual, count-based check (see JM60). | service/JournalReconciliationService.groovy:38-48 | Low | code-reading |
| A2 | PARTIAL | Journal posting now fails hard, but a failed delete of an old voucher is only logged. | service/TransactionService.groovy:359-360 | Medium | code-reading |
| A3 | PARTIAL | Purchase and cost of goods: cost is skipped when the average price is 0, stock-in ignores the discount, and only single-line bills are handled. | service/TransactionService.groovy:243, :266-274 | Medium | code-reading |
| A4 | PARTIAL | Journal on delete: there is no delete for transactions, cash payments or transfers, and deleting an initial payment leaves its leg (see G41). | service/PaymentService.groovy:239; controller/TransactionPaymentController.groovy:79, :90 | Medium | code-reading |
| A5 | PARTIAL | GST is in the ledger for sales and purchases only; expenses carry no GST and no GST payment to the government was found. | service/TransactionService.groovy:196-222; service/ExpenseService.groovy (no GST field) | Medium | code-reading |
| G40 | PARTIAL | Duplicated logic left: invoice lines do their own GST maths; active-account filter differs; party ledger looked up by loading all accounts. | entity/ledger/InvoiceLineItem.groovy:102-103; service/AccountingReportService.groovy:66, :223; service/PartyLedgerAccountService.groovy:62; service/JournalBackfillService.groovy:178 | Low | code-reading |
| G41 | OPEN | Deleting an initial payment leaves its bank leg in the journal. | service/PaymentService.groovy:236-239 | Medium | code-reading |
| OI36 | OPEN | A new account has no category until the next restart, so trial balance and balance sheet leave it out. | service/AccountService.groovy:48-69; config/StartupSeed.groovy:84-90; service/LedgerReportService.groovy:61 | Medium | code-reading |
| L46d | OPEN | Bulk import in UPDATE mode never re-posts the journal. No caller of this service exists today. | service/BulkImportService.groovy:235-248 | Low | code-reading |

## Owner decisions needed
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| L46a | OPEN | A cash receipt does not settle open invoice dues; it becomes an advance. | service/CashPaymentService.groovy:95-110 | Medium | code-reading |
| L46b | OPEN | A BOTH-type party's opening dues sit in Supplier Advances. | service/PartyLedgerAccountService.groovy:101-102 | Medium | code-reading |
| L46c | OPEN | There are no credit or debit notes. | src/main (nothing found) | Medium | code-reading |
| L46e | OPEN | PROPRIETOR cash payments go to the advance accounts. | service/PartyLedgerAccountService.groovy:95-96 | Low | code-reading |
| L46g | OPEN | The transaction create form has no date field; the date is always today. | controller/TransactionController.groovy:140 | Medium | code-reading |
| #08b | OPEN | createAdjustmentEntry has no screen or caller, handles purchases only and posts no journal. | service/FinancialYearService.groovy:190-231 | Low | code-reading |
| #09 | OPEN | An account that is in use cannot be deactivated, while the confirm text says existing bills stay as they are. | service/AccountService.groovy:338-347; templates/accounts.html:129 | Medium | code-reading |
| #15 | OPEN | TransactionStatus has a single value; its use case is still to be explained to the owner. | entity/ledger/TransactionStatus.groovy:4 | Low | code-reading |
| SG65 | OPEN | Multi-line bill import saves only the first line (a message says so). | controller/BillImportController.groovy:253 | Medium | code-reading |
| SG67 | OPEN | Backups do not include attachment files. | entity/Document.groovy:35; service/DataPortabilityService.groovy (never reads storagePath) | Medium | code-reading |

## Doc/comment fixes
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| NEW1 | OPEN | Close-year text says profit goes to Retained Earnings; the code posts it to Capital. | templates/firm-settings-form.html:211; controller/SettingsController.groovy:46; code: service/FinancialYearService.groovy:139-146 | Low | code-reading |
| NEW2 | OPEN | settleParty is dead code; it would post no journal if it were ever called. | service/SettlementService.groovy:61 | Low | code-reading |
| NEW3 | OPEN | The edit error says to delete the transaction, but there is no transaction delete. | service/TransactionService.groovy:386 | Low | code-reading |
| OI37 | OPEN | The reconciliation comment has the variance sign the wrong way round. | service/PartyReconciliationService.groovy:127 (vs :149) | Low | code-reading |
| OI39 | OPEN | Comments say 0 means no cap; in fact null means no cap and 0 is a zero cap. | service/CashPaymentService.groovy:85; service/TransactionService.groovy:105; entity/party/Party.groovy:123 | Low | code-reading |
| #05 | PARTIAL | The B2B cash block is removed, but the payment page banner still says cash is not allowed. | templates/transaction-payment-form.html:29 | Low | code-reading |

## Housekeeping
| ID | Status | What is wrong | Where | Severity | Proof |
|---|---|---|---|---|---|
| OI42 | OPEN | Baseline test errors: AtomicDualWriteAuditTest (3) and IntensiveBusinessLogicTest (1). | src/test/groovy/com/trading/app/AtomicDualWriteAuditTest.groovy; src/test/groovy/com/trading/app/IntensiveBusinessLogicTest.groovy | Low | code-reading |
| OI43 | OPEN | findAllWithProducts is defined and never used. | repository/InventoryRepository.groovy:25 | Low | code-reading |
| OI44 | OPEN | Firm import FK map still lists TARGET_TRANSACTION_ID for PAYMENT_HISTORY, a column removed in 5e2d2a0. Effect on import not proven. | service/DataPortabilityService.groovy:439 | Low | code-reading |
| OI45 | OPEN | No screen records asset depreciation: no template posts to /assets/record-depreciation, so depreciation never reaches the books from the UI. | controller/AssetController.groovy:73 | Medium | code-reading |
| OI46 | OPEN | Validation gaps: payment amount has no maximum; validatePhone and validateStringMinLength have no caller (no backend phone check); no validator tests. | util/InputValidator.groovy; docs/VALIDATION_MASTER_PLAN.md | Low | code-reading |
| G40-JS | OPEN | Form validation JavaScript is copied between the create and edit transaction forms. | templates/transaction-form.html:608, :714; templates/transaction-edit-form.html:792, :892 | Low | code-reading |

## Fixed
| ID | Status | What | Commit |
|---|---|---|---|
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

## Owner decisions already given (read.txt)
- #01: one side of a bill is always ours; the fuzzy check only confirms; the top name is the seller.
- #02: keep a last-sequence counter; gaps are fine.
- #04: opening balance is not editable; show the real number.
- #05: only "no bill" for B2B; any payment mode is allowed.
- #07: do it only after a correctness check.
- #10: every configured firm gets backups on its own schedule.
- #15: get the use case first.

Each OPEN/PARTIAL item needs the owner's go-ahead before code changes; prove accounting gaps with a failing test first.
Auth, tenancy and backup changes (F1, F2, F3, #10) need human review.
