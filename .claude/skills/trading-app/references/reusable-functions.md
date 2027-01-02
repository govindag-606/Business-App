# Reusable functions — search here before writing new code (checked 2026-12-24)
Paths are under `src/main/groovy/com/trading/app/`. Verify the name still exists before relying on it.

| Need | Use |
|---|---|
| Validate input at a controller/service boundary | `util/InputValidator.validate*` — Amount, DecimalRange, IntRange, Quantity, Rate, Id, LocalDate, Required, StringLength, StringMinLength, Description (3-500), Phone, Gstin (trims + uppercases), PaymentMode, PaymentType, Party, Product, Account, Transaction |
| Rounding / zero / scale | `util/AppConstants` — `ZERO`, `HUNDRED`, `DECIMAL_SCALE`, `CALCULATION_SCALE`, `END_OF_DAY_*`, `HISTORY_DAYS_30/90`. Money is BigDecimal, `setScale(2, HALF_UP)` |
| Show rupees (en-IN 1,23,456.00) | `util/Inr.fmt` |
| CSV out | `util/CsvEscaper.escape`/`row`, `util/StatementCsv` (statements, Tally names), `util/LedgerCsvExporter.buildLedgerCsv`, `TransactionExportService` |
| Tally group, balance-sheet head and owner words of an account | `util/LedgerGroup` |
| From / to dates of a report | `InputValidator.validatePeriod(from, to)` (static) |
| Correct the voucher of an edited record | `JournalService.correct(sourceRef, narration, moneyChanged, movedTo) { date -> post }` |
| Refuse a change to something dated in a closed year | `JournalService.requireOpenYear(sourceRef, what)` |
| GST for a line / transaction | `service/GstCalculator.calculateGst`, `calculateGstAmount`, `calculateLineTotal`, `isExempt` |
| Financial year of a date, FY lock | `FinancialYearService.calculateFinancialYear`, `isEditable`, `getClosedFinancialYears` (cached) |
| FY dates / label (fixed 1 April – 31 March) | `util/FinancialYears.startOf(date)`, `labelOf(date)`, `startOf(label)`, `endOf(label)`. Never hard-code `LocalDate.of(y, 4, 1)` |
| Single-line GST amount | `Transaction.applyProductGst()` (then `calculateAmount()`); formula `GstCalculator.calculateGstAmount` (static) |
| Journal account of a party's advanceReceived / advanceGiven | `PartyLedgerAccountService.advanceBalanceAccount(party, receivedSide)` |
| Next invoice number | `InvoiceSequenceService.nextForFinancialYear` (`peekNextForFinancialYear` for display) |
| Post a double-entry voucher | `JournalService.post` (+ `debit`/`credit` line builders, `validate`) |
| Ledger account for a party | `PartyLedgerAccountService.getOrCreateForParty` |
| System (chart) account by name | `AccountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)` (tenant-filtered, includes inactive); in controllers `AccountService.findSystemAccount(name)` (active only). Never `findAll().find { it.isSystem ... }` |
| Closed / closable financial years | `FinancialYearService.getClosedFinancialYears` (cached per firm), `getClosableFinancialYears` |
| Seed chart of accounts | `ChartOfAccountsSeeder.seedForAllFirmUsers` |
| Account balance / default cash | `AccountService.computeBalance`, `getDefaultCashAccount`, `findDefaultCashAccount`, `getAllAccountsWithBalance`, `assertNotLiability`, `isAccountUnused`, `deactivateAccount` |
| Party balances, ledger, summary | `PartyBalanceService.getPartyLedger`, `getPartySummary`, `getOpeningBalance`, `getAdvanceSummary`, `calculateNetPosition`, `recalculatePartyBalance` (PartyService delegates to these) |
| Balance maths without DB | `BalanceCalculator.calculateBalancesByType`, `calculateNetPosition`, `calculateSettlementStatus`, `sumTransactionsDue` |
| Advance usable / consume / reverse | `AdvanceBalanceCalculator.calculateAvailableAdvance`, `calculateUsableAdvance`, `consumeForTransaction`, `reverseConsumption`, `recordGiven`, `recordReceived`, `refundReceived`, `validateAdvanceAmount`, `refreshFromEvents(party, cashPayments, transactions)` (re-derives cached advanceReceived/Given from event stream after a delete/edit) |
| Post opposite journal entry (reversal, for delete/edit) | `JournalService.reverseBySourceRef(sourceRef, reversalDate, reversalFinancialYear?)` — per-original-entry idempotent, swaps Dr/Cr, writes `reverse:entry:<id>` marker |
| Searchable dropdown | any `<select data-search="hint">` + `js/search-select.js`; `data-suggested="3,7"` puts options first; `<input data-search-url="/products/hsn">` asks the server |
| Find an HSN/SAC code by digits or words | `HsnList.find(text)` |
| Unit spelling, KG/MT/QTL, LTR/KL conversion | `util/UnitOfMeasure.of`, `factor(from, to)` |
| How alike two product names are | `util/BillNameMatcher.productLikeness` |
| Fuzzy firm-name match (for bill import) | `util/BillNameMatcher.normalizeName`, `levenshteinDistance`, `fuzzyNameMatch` |
| Tenant tables + source-ref remap (for firm backup) | `DataPortabilityTenantTables.TENANT_TABLES` (keyed on FIRM_ID; USER_CAPABILITY and PERMISSION_AUDIT included, FK → APP_USER), `SOURCE_REF_TABLES`, `tenantTablesChildrenFirst()`, `remapSourceRef(ref, remap)`. `APP_USER` sub-users are handled separately in `FirmBackupBundle.importSubUsersFromCsv` |
| Settlement analysis (settle-all removed 04785c8) | `SettlementService.getSettlementAnalysis` |
| Stock on hand / for a sale | `InventoryService.getQuantity`, `availableForNewSale`, `availableForEditSale`, `recalculate`, `getAveragePrice`; low stock `StockAlertService.getLowStockAlerts` |
| Filter transactions list | `TransactionFilterService.filter` with `dto/TransactionFilterCriteria` |
| Firm settings (returns unsaved default if none) | `FirmSettingsService.getSettings`, `saveSettings` |
| Bill / document files | `DocumentService.uploadDocument`, `uploadBillBytes`, `getPrimaryBill` |
| Party/transaction lookups for update | repositories' `findByIdForUpdate` (pessimistic write lock) before changing balances |
| Validate transaction export date range / format | `TransactionExportValidator.validateDateRange`, `validateFormat` |
| Errors | `exception/*`: `ValidationException`, `DomainException`, `InvalidTransactionException`, `InvalidPartyException`, `BusinessRuleViolationException`, `AdvanceBalanceException`, `ReconciliationException`, `InvalidProductException`; `GlobalExceptionHandler` renders them |
| Force a user to change password on next login | set `User.mustChangePassword = true` (column `must_change_password`); `security/MustChangePasswordInterceptor` redirects every request (except /login, /logout, /error, static assets, and `/me/change-password`) to `/me/change-password`; `UserService.updatePassword` clears the flag |
| Role / capability constants, hierarchy, authority names | `security/Roles.ADMIN|FIRM_ADMIN|FIRM_EDITOR|FIRM_VIEWER` (+ `FIRM_ROLES`, `SUB_USER_ROLES`, `isFirmRole`, `isSubUser`); `security/Capabilities.CAN_EXPORT|CAN_BACKUP_RESTORE|CAN_IMPORT_BILL|CAN_MANAGE_USERS` (+ `ALL`, `isValid`, `authority(cap)` — strips the `CAN_` prefix, e.g. `CAN_EXPORT → "CAP_EXPORT"`, so DB stores `CAN_*` and `@PreAuthorize("hasAuthority('CAP_*')")` reads naturally) |
| Who is the current firm's owner (for data queries) | `TenantInterceptor` resolves sub-user sessions to the firm owner's id via `user.parentFirmUserId ?: user.id`; `UserRepository.findFirmOwners()` for admin iteration |
| Sub-user admin (create / edit / deactivate / reset password / soft-delete) | `service/FirmUserService` (owner-only, same-firm checks, audit on every write); controller: `/firm/users/**` (gated by `CAP_MANAGE_USERS`) |
| Audit a role / capability / active change | `service/PermissionAuditService.record(ownerUserId, targetUserId, changedByUserId, changeType, oldValue, newValue)`; types `PermissionAudit.TYPE_ROLE_CHANGE | TYPE_CAPABILITY_GRANT | TYPE_CAPABILITY_REVOKE | TYPE_ACTIVE_CHANGE` |
| Gate an endpoint by role or capability | `@PreAuthorize("hasRole('FIRM_EDITOR')")` / `hasRole('FIRM_ADMIN')` / `hasAuthority('CAP_EXPORT')` etc. — `@EnableMethodSecurity` is on in `SecurityConfig`; path-based gates also live in SecurityConfig |
