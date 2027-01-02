# Architecture (checked 2026-12-24 on feature/standardise 4094c16)

## Stack
Spring Boot 3.2.11 · Java 17 · Groovy 4.0.22 (gmavenplus) · Thymeleaf · Spring Security (form login, BCrypt) · Spring Data JPA / Hibernate ·
H2 file DB · Caffeine cache · PDFBox 3 (bill PDFs) · commons-csv. Only `src/main/java/com/trading/app/TradingApplication.java` is Java; everything else is Groovy.
No new dependencies without the owner's approval.

## Layers
```
browser ─▶ controller (31) ─▶ service (50) ─▶ repository (20) ─▶ H2 ./data/tradingdb
                │                  └─▶ JournalService.post (same @Transactional) ─▶ journal_entry / journal_line
                └─▶ Thymeleaf template (47, all wrapped by layout.html)
```
Packages under `src/main/groovy/com/trading/app/`: `config` (Security, Web, Hibernate, StartupSeed), `controller`, `service`, `repository`,
`entity` (+ `entity/account`, `entity/ledger`, `entity/party`), `dto`, `exception`, `security` (tenant), `util`.
Old event/saga pattern was removed in 7d63511; everything is plain ACID service calls + pessimistic locks.

## Users, firms, tenancy
- `User` (`app_user`): `role` = `ADMIN` or `FIRM`. One FIRM user = one firm (tenant). ADMIN only manages users/backups (`/admin/**`).
- Tenant column `ownerUserId` with Hibernate `@TenantId` on almost every entity (Party, Product, Transaction, Account, JournalEntry/Line, FirmSettings, ...). Hibernate does not apply the tenant filter to load-by-id, so `HibernateConfig` sets `repositoryBaseClass = TenantAwareRepository`: `findById`/`deleteById` of another firm's row = not found (04785c8).
- Per request: `TenantInterceptor` (registered in `WebConfig`) → `TenantContext.setUserId(user.id)` for FIRM, `-1` for ADMIN → `CurrentTenantResolver` gives Hibernate the id.
- No context (tests, scheduler, admin) → tenant `-1` → firm rows invisible and inserts fail with
  "assigned tenant id differs from current tenant id". Tests and jobs must call `TenantContext.setUserId(...)` and `clear()` after.
- Raw SQL / H2 console ignore the tenant filter.

## Security
- `config/SecurityConfig.groovy`: everything authenticated except static, `/login`, `/.well-known/**`; `/admin/**` and `/h2-console/**` need ROLE_ADMIN, `/backup/**` needs FIRM_ADMIN. `SignedInUserFilter` ends a session when the login is switched off or its role, rights or password change. A full restore signs the admin out: the logins come with the backup.
- CSRF disabled and `/admin/restore` runs SQL scripts: acceptable only because `server.address=127.0.0.1`. Exposing on LAN needs CSRF tokens in forms + review first.
- Bootstrap admin `admin`; password from `app.admin.password` or generated once and printed at first startup (never print or store it).
- Any change to auth, tenancy, backup/restore or user handling: flag for human review.

## Config
| File | Key facts |
|---|---|
| `application.properties` | H2 `jdbc:h2:file:./data/tradingdb`; `ddl-auto=${JPA_DDL_AUTO:validate}` (never `create-drop`: wipes data on devtools restart); `spring.flyway.baseline-on-migrate=true`, `baseline-version=0` (so V1 runs on an existing DB); isolation READ_COMMITTED; lock timeout 5 s; Hikari 20; Caffeine 500/1h; locale `en-IN` fixed; port 8080 on 127.0.0.1; multipart 200 MB; logs WARN except `StartupSeed`, `BackupSchedulerService` |
| `src/test/resources/application.properties` | in-memory H2, `create-drop` |
| `messages.properties`, `messages_es.properties` | i18n strings |
Schema = Flyway (since 2026-12-28): `src/main/resources/db/migration/V1__baseline.sql` (generated from the entities; enum CHECK lists left out on purpose) is an IF-NOT-EXISTS script: it builds an empty DB and fills in missing tables/columns/FKs on an existing DB without history (baselined at 0, then V1 runs). Hibernate only validates.
`V3__transaction_invoice_fields.sql` adds `payment_terms`, `due_date`, `eway_bill_number` to transaction; `V4__income_expense_ref_remarks.sql` adds `reference_number`, `remarks` to income and expense.
Rule for every entity change: add `V<n+1>__what.sql` (never edit a released file); a new NOT NULL column needs a DEFAULT. Otherwise the app stops at startup with "Schema-validation: missing column".
Backups carry their schema version (full: `flyway_schema_history` table; firm: `schemaVersion` in manifest). Restore (`BackupVersionService`): no version or newer than the app = refused, DB unchanged; older = migrated forward by the same V scripts (firm bundle: upgraded in a temporary in-memory H2 first, then imported). Version 9 or older: `addFirms` makes the firm rows V10 expects; one firm's backup then restores the books only. The migration scripts are the rules (new column DEFAULT = value old rows get). Backups made before 2026-12-28 have no version and are refused (owner: none needed). A new tenant table must also be added to `DataPortabilityService` TENANT_TABLES.
`StartupSeed` still runs data clean-ups and logs row counts at boot.

## Data model (tables)
| Area | Entity (table) |
|---|---|
| Firm | `User` (app_user), `FirmSettings` (firm_settings: firmName, ownerName, gstNumber=GSTIN, isRegistered, state/stateCode, financialYearStart, backupFrequency/RetentionCount/Directory, invoiceNotes/Terms, overdueThresholdDays, defaultBankAccountId) |
| Parties | `Party` (party: openingBalance(+Date), currentBalance, advanceGiven, advanceReceived, getAdvanceBalance(), gstNumber, isRegistered, maxTransactionAmount), `SavedAddress`; enums `PartyType` SUPPLIER/BUYER/BOTH/PROPRIETOR, `PartyCategory` INDIVIDUAL(B2C)/BUSINESS(B2B) |
| Products / stock | `Product` (gstRate, hsnCode, unit, openingStock, openingStockRate, minStockLevel; no costPrice field), `Inventory` |
| Trading | `Transaction` (transaction; `TransactionType` SALE/PURCHASE, `TransactionCategory` STOCK/CASH_ONLY, `TransactionStatus` ACTIVE; payment_terms, due_date, eway_bill_number), `InvoiceLineItem`, `InvoiceCounter` |
| Money | `PaymentHistory` (payments against a transaction; `PaymentMode` CASH/CHEQUE/ONLINE/BANK_TRANSFER/OPENING/ADVANCE), `CashPayment` (party-level RECEIVED/PAID, advances, opening), `Account` (`AccountType` CASH/BANK/LIABILITY/LEDGER, `AccountCategory`), `AccountTransfer` |
| Ledger | `JournalEntry` (`VoucherType` SALE/PURCHASE/RECEIPT/PAYMENT/CONTRA/JOURNAL), `JournalLine` (Dr/Cr per account) |
| Other books | `Expense` (`ExpenseCategory`), `Income` (`IncomeCategory`), `Asset`; expense and income have reference_number, remarks |
| Bank statement | `BankStatementLine` (table `transaction_reconciliation`, V16): account, date, amount, `moneyIn`, text; `status` holds only what a person decided: MATCHED with `matchedRef` = `source_ref` of the vouchers (comma between them), UNMATCHED = set aside, else PENDING |
| Files | `Document` (`DocumentKind` PRIMARY_BILL/SUPPORTING) |
`MoneyMovement` is a shared non-entity helper type.

## Repo documents (reference, may lag the code)
- `docs/index.html`: the one document for everybody, what the app does and how it is built (written from the code 2027-01-02; change it with the code). The older pages (`modules/*.html`, `data-model.html`, `glossary.html`, `accounting-refactor.md`) are in `docs/archive/2026-architecture/` and no longer true everywhere
- `docs/archive/2026-issue-inputs/read.txt` (owner's decisions), `docs/archive/2026-issue-inputs/suggest.txt` (outside review), `docs/issues/index.html`
- `docs/archive/2026-07-audits/` (`AUDIT_PARTY_CATEGORY.md`, `BUSINESS_QA_AUDIT.md`, 2026-07-08 audits, historical), `docs/VALIDATION_MASTER_PLAN.md` (form validation plan)
- `.github/appmod/appcat/` is a one-off Azure migration scan (Feb 2026), not CI.
