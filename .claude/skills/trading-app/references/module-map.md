# Module map: symptom → where to look first (checked 2026-12-24)
Paths under `src/main/groovy/com/trading/app/`, templates under `src/main/resources/templates/`.
Most-changed files (last 200 commits): PartyBalanceService 36, TransactionController 35, TransactionService 26, party-history.html 20, party-form.html 18, Transaction 17, layout.html 16.

| Symptom / area | Look first | Then |
|---|---|---|
| Party balance, outstanding, advance wrong | `service/PartyBalanceService` (`getPartyLedger`, `entryKind` routing) | `BalanceCalculator`, `AdvanceBalanceCalculator`, `AdvanceService`, `party-history.html`, `party-summary.html` |
| Opening balance | `PartyService.createParty`/`updateParty`, `CashPaymentService` (mode OPENING) | `party-form.html` |
| Sale/purchase create or edit fails / wrong total | `controller/TransactionController`, `service/TransactionService`, vouchers: `service/BillVoucherService` | `TransactionValidator`, `entity/ledger/Transaction` (`calculateAmount`, invoice eligibility), `InvoiceLineItem`, `transaction-form.html`, `transaction-edit-form.html` |
| Invoice page / number | `TransactionController` `/{id}/invoice`, `invoice.html` | `InvoiceSequenceService`, `InvoiceCounter`, `GstCalculator` |
| Payment against a bill | `controller/TransactionPaymentController`, `service/PaymentService` | `transaction-payment-form.html`, `PaymentHistory` |
| Party-level cash payment / advance | `CashPaymentController`, `CashPaymentService`, `CashPaymentFactory` | `AdvanceBalanceCalculator` |
| Settlement / party reconciliation | `SettlementService`, `PartyReconciliationService` | `party-reconciliation.html` |
| Reports wrong (P&L, BS, TB, day book, ledger) | `LedgerReportService`, `StatementService`, `JournalService` | see journal.md; `JournalReconciliationService` |
| A name or group in a report or CSV | `util/LedgerGroup`, `util/StatementCsv` | `StatementExportController` |
| Profit or stock value wrong after an edit | `InventoryService.recalculate` (`walk`, `postCosts`) | journal.md "Edit / delete" |
| "Chart account 'X' not seeded" | `ChartOfAccountsSeeder` | `StartupSeed`, test setup |
| Dashboard numbers / reports page | `DashboardController`, `ReportService`, `PartyRankingService`, `StockAlertService` | `dashboard.html`, `reports.html` |
| Stock wrong / low-stock alert | `InventoryService`, `StockAlertService` | `Inventory`, `Product.openingStock`, `inventory.html` |
| Bill PDF import | `BillTextParser` (`detectDirection`, `besideOrBelow`, `nameAbove`), words with place: `BillRows`, heading: `BillTable`, goods: `BillLineItems`; saving all ticked lines in one transaction: `BillCommitService` | `BillImportService`, `bill-import-review.html` + `js/bill-import-review.js`, `js/search-select.js`; flow `docs/archive/2026-architecture/flows/bill-import-to-ledger.html` |
| HSN code, its search on the product form | `HsnList` (`hsn-sac.tsv`, made by `scripts/hsn-list.py`), `InputValidator.validateProduct` | `product-form.html`, `search-select.js` |
| GST amount | `GstCalculator` | `Product.gstRate`, `InvoiceLineItem` |
| FY close / "cannot edit closed" | `FinancialYearService` | repositories' `closeFinancialYear` |
| Accounts, transfers, loans | `AccountService`, `AccountTransferService`, `LoanService` | `account-form.html`, `accounts.html`, `loan-repay-form.html` |
| Bill cancelled / cannot be cancelled | `BillCancellationService` | `transaction-edit-form.html` |
| Credit / debit note, returned goods | `CreditDebitNoteService` | `InventoryService.recalculate`, `credit-debit-note-form.html` |
| Expense / income / asset | `ExpenseService`, `IncomeService`, `AssetService` | their forms |
| Bank statement check: a line not found, or found wrongly | `ReconciliationService.overview` (pairs lines with `JournalLineRepository.findLiveMoves`), `BankStatementParser` (headings, dates, direction) | `reconciliation.html` |
| Backup / restore / CSV export-import | `BackupSchedulerService` (hourly `runIfDue`), `DataPortabilityService` (files: `FirmBackupBundle`, `FullBackupBundle`, attached files: `BackupAttachments`), `BackupVersionService` | `AdminController`, `BackupController`, `backup.html`, `data-admin.html` |
| Login, users, wrong firm's data visible / missing | `config/SecurityConfig`, `security/SignedInUserFilter` (login, role and rights read again on every request), `security/TenantInterceptor`, `CurrentTenantResolver` | `UserService`, `AdminUserController` — security-sensitive, flag for review |
| Access control (roles / capabilities / audit) | `security/Roles`, `security/Capabilities`, `service/UserDetailsServiceImpl` (grants `ROLE_*` + `CAP_*`) | `controller/FirmUserController`, `service/FirmUserService`, `service/PermissionAuditService`, `entity/UserCapability`, `entity/PermissionAudit` |
| Sub-user cannot log in though admin says active | `UserDetailsServiceImpl.loadUserByUsername` (owner-active check) | parent `app_user` row's `active` + `deleted_at` |
| Form field ignored on save | the controller's POST handler (unbound `@RequestParam`) | DTO in `dto/` |
| Form won't submit, no message | template HTML5 attrs + JS bounds initial values | `layout.html` (page `<head>` dropped) |
| Menu: which place a page belongs to, what is listed below it | `util/Menu` (`@menu`), `layout.html` | `TemplateContextAdvice` gives path and `?type=` |
| Page asset (CSS/JS) not loading | `layout.html` | known-patterns.md |
| Boot fails: ConflictingBeanDefinition | stale `target/classes` | `scripts/check-stale-classes.sh`, `./mvnw clean` |
| Search | `SearchService`, `SearchController` | `search.html` |
| Documents attached to bills | `DocumentService`, `DocumentController` | `Document` |

What each part does and its rules: `docs/index.html`. Older per-module notes (not kept up): `docs/archive/2026-architecture/modules/`.
