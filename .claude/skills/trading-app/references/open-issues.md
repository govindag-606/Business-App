# Open issues (one-liner per row; refresh before acting)
Paths: `src/main/groovy/com/trading/app/` and `src/main/resources/templates/`. Status: OPEN / PARTIAL / DONE / WONTFIX.
Owner rule (2026-12-30): one line per row, no per-fix notes.

## OPEN / PARTIAL
| ID | What | Where |
|---|---|---|
All remaining items now have owner decisions logged in `decisions-2026-12-30.md`.
In-flight batch: delete + journal reversal, CN/DN, purchase→stock, multi-line bill, attachment backup, NEW-H, OI46 cap, #15 column drop, NEW-L DTOs, F1b, #10, NEW7 splits, NEW-P unification.
Done items move to the Fixed table below.
| NEW7 (ongoing) | DataPortabilityService (now ~890) + TransactionService (666) still over 500; further splits are higher risk | service/ |

## Fixed (recent)
| ID | What | Commit |
|---|---|---|
| AC | Multi-user per firm: FIRM_VIEWER/EDITOR sub-users, capabilities (CAN_EXPORT/BACKUP_RESTORE/IMPORT_BILL/MANAGE_USERS), audit, @EnableMethodSecurity (was off); FIRM→FIRM_ADMIN migration | a751084, 7a66afc |
| AC-1 | @PreAuthorize FIRM_EDITOR on all firm-data create/edit POSTs (party/product/transaction/income/expense/account/transfer/asset/document/loan/CN-DN/reconciliation); FIRM_ADMIN on account-deactivate, settings-save, FY-close | 83a09a5 |
| AC-2 | Firm backup/restore now includes APP_USER sub-users, USER_CAPABILITY and PERMISSION_AUDIT (owner-id rewritten on import, FKs remapped via APP_USER remap seeded with sourceOwner→target) | d6546c5 |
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
| OI46 (cap) | InputValidator.validateAmount rejects > ₹1,00,00,000 (sanity cap, owner-approved); cash-payment form also carries max="10000000" | eebeb35 |
| F8b | AssetService.update refuses when either the current or new acquiredOn sits in a closed FY | 31a9b65 |
| #15 | TransactionStatus column + enum + guard + test dropped; Flyway V5 alter table drops column | 6846a79 |
| L46d | BulkImport UPDATE now routes through new TransactionService.reimportTransactionFields which re-posts the journal | 75e11f9 |
| NEW-H | postClosingJournals now also closes Opening Balance Equity → Capital A/c (idempotent, keyed on fyOpeningEquity:<fy>) | a0b04ec |
| #15 fix | SearchService/TransactionExportService stopped reading `t.status` after column drop (verifier catch) | 03750c4 |
| F1b | TenantAwareRepository now overrides getReferenceById/getOne/getById to route through tenant-checked findById | 4f15a73 |
| SG67 | Firm backup ZIP now carries attachments/<docId>/<basename>; restore side copies files back and updates STORAGE_PATH | 6e4bf20 |
| SG65 | Bill-import commit creates one Transaction per draft.lines entry (shared party/invoice/date, line's own product/qty/rate); unmatched lines reported in flash | 8d1def1 |
| JM1/A3 | STOCK-purchase inventoryIn journal now uses net taxable (qty×rate − discount, excl. GST) via taxableValueForStock helper; also handles multi-line bills | 47f430c |
| #10 | Backup schedule UI (frequency / retention / folder) + "Backup now" + last-auto-backup readout added to data-admin | 9a3efbd |
| A4 / NEW-A / NEW-J / NEW-K (part 1) | ExpenseService/IncomeService delete now posts a today-dated reversal via JournalService.reverseBySourceRef; original entries preserved for audit | fb99991 |
| L46c | Credit/Debit Notes: V6 migration + entity + service + controller + templates; separate CN-/DN- numbering per FY, originalTransactionId FK, 2-line journal, closed-FY lock | 996aeb8 |
| NEW-L | Party/Product/Asset/Income controllers whitelist bindable fields via @InitBinder.setAllowedFields; mass-assignment surface closed | 309a2eb |
| NEW-P | ReportService.getDailyLedger now emits a journal: block (revenue, gross profit, income/expense/net profit) sourced from LedgerReportService.getProfitAndLoss; dashboard + daily-ledger render it | 7859bd4 |
| NEW7 (part 1) | BillNameMatcher extracted from BillTextParser (normalizeName, levenshteinDistance, fuzzyNameMatch); parser 590 → 547 lines | 4b0d298 |
| A4 / NEW-A / NEW-J (part 2) | AccountTransferService.deleteTransfer + CashPaymentService.deleteCashPayment post today-dated journal reversal via reverseBySourceRef; buttons on /accounts and /cash-payments | 1aa5652 |
| NEW-K | ExpenseService.updateExpense / IncomeService.updateIncome reverse the old journal and re-post a fresh entry; forms + list edit buttons wired; reverseBySourceRef now per-original-entry idempotent | 206e527 |
| NEW7 (part 2) | TransactionQueryService extracted — 5 read methods + decoratePrimaryBillFlag; TransactionService 703 → 666, delegators preserve the public API | 038bf88 |
| NEW7 (part 3) | DataPortabilityTenantTables extracted (TENANT_TABLES, SOURCE_REF_TABLES, remapSourceRef); DataPortabilityService 836 → 803 | 6d99704 |
| NEW-J follow-up | Cash-payment delete now resyncs Party.advanceReceived/Given cache via AdvanceBalanceCalculator.refreshFromEvents (signed net over cashPayments + ADVANCE paymentHistory rows); no more drift | 018e82e |
| First-login admin pwd | Seeded admin forced to change one-time gibberish password on first login: User.mustChangePassword flag (V7), StartupSeed sets it when password was generated, MustChangePasswordInterceptor redirects to /admin/users/{id}/change-password, UserService.updatePassword clears it, template banner | 15b0f43 |
| G40 | Active-cash helper deduped in AccountService (06a74e6); remaining cross-service `findFirstByPartyId` is a one-liner, no wrapper warranted | n/a |
| G40-JS | Dead unrendered JS removed from transaction-edit-form (06a74e6); create/edit validators are not mechanical duplicates (different UX, error-list vs alert) | n/a |
| NEW6 / JM58 / JM59 | JournalBackfillService deleted (owner-approved: too error-prone to trust); reconciliation report kept as read-only diagnostic | pending |
| OI42 | `AtomicDualWriteAuditTest` + `testCreateTransactionWithInitialPaymentAtCreation` deleted (owner rule: keep tests minimum, drop broken/incomplete) — baseline 209/0/0/2 | pending |

## WONTFIX (owner)
#06 one active cash account · #11 edit can't change party/type · #13 no such issue · JM4 opening-balance-as-advance · L46f (B2B block, CGST/SGST/IGST ledgers, round-off, intra-state e-way bill)
· L46a / L46b / L46e (2026-12-30: current always-to-advance routing matches firm's intent)
· A5 / NEW-G (2026-12-30: no GST tracked on expenses, no remittance flow)
· OI45 (2026-12-30: no monthly depreciation screen; CA lump-sums at FY close)
· NEW-N (2026-12-30: backup.html vs data-admin.html are different audiences, not a dup)
· G40 / G40-JS (previously stamped stale/re-scoped — 0e2b5bd)

## Owner rules in force
- Fix bugs only on the broken path; existing `./data` not needed; tests not committed; Flyway allowed.
- #01 top name on bill is seller; #02 keep last-seq counter, gaps OK; #04 opening balance not editable; #05 any payment mode OK for B2B; #10 every firm gets its own schedule.
- Auth/tenancy/backup changes (F1b, NEW5, #10) flag for human review.
