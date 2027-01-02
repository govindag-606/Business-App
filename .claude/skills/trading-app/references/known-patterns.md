# Known patterns: symptom → cause → check
Each row came from a real bug in this repo. Add a row when a new cause is found.

| Symptom | Cause | Check / fix |
|---|---|---|
| "Transaction not found", "Party must be selected" right after editing a template | `ddl-auto=create-drop` wiped data on devtools restart | `application.properties` must say `validate` (default via `JPA_DDL_AUTO`), never `create-drop` |
| App stops at startup: "Schema-validation: missing column/table" (since 2026-12-28) | entity changed without a Flyway migration | add `src/main/resources/db/migration/V<n+1>__what.sql` (NOT NULL columns need a DEFAULT); never edit V1 |
| `paidAmount`/`dueAmount` stays 0 in a test after saving a payment | `@Formula` evaluated at load; session returns cached entity | `flush()` + `entityManager.evict(txn)` before re-reading |
| "assigned tenant id differs from current tenant id: X!=-1" | code ran without `TenantContext` (test, scheduler, admin) | `TenantContext.setUserId(firmUserId)` … `clear()` |
| Admin sees empty lists on firm pages | by design: ADMIN gets tenant -1 | log in as the FIRM user |
| "Chart account 'X' not seeded; cannot post journal" | journal posting is fail-hard (a7033b6); firm/test has no chart | run `ChartOfAccountsSeeder` for that firm; in tests seed in setup |
| A form saves without its own check; console "validate... is not defined" | the script stood after the `.content` element, so the layout dropped it | keep `<script>` inside `.content`; `PathCases.opens` checks every page (2027-01-01) |
| Form refuses to submit silently; console "An invalid form control is not focusable" | hidden input invalid because JS set `max=0` before AJAX bound arrived | seed JS bounds from a server-rendered model value |
| HTML5 validation "not working" per user | browser extension/tooltip off-screen | prove with Playwright: `input.validity`, `form.reportValidity()` |
| Page CSS/JS from its `<head>` never loads (e.g. unstyled flatpickr calendar) | `layout.html` keeps only `.content` | move asset into layout or `.content`; prefer native inputs |
| Submitted field silently not saved (e.g. GST number, overdueThresholdDays) | POST handler had no `@RequestParam`/binding for it | check the controller handler and DTO |
| Party ledger ignores cash rows | description text matching ("Payment" vs "payment", "Cashew" matching "cash") | classify by `entryKind`, never by description text |
| Advance shown on wrong side | sign confusion between given/received | use `advanceGiven`/`advanceReceived`; SALE uses received, PURCHASE uses given |
| ₹0.01 drift in totals | BigDecimal division without scale | `setScale(2, HALF_UP)`; `GstCalculator` halves with scale |
| Boot: ConflictingBeanDefinitionException after rename/move | stale `.class` left by gmavenplus incremental build | `scripts/check-stale-classes.sh`; `./mvnw clean` |
| Maven: "invalid flag: --release" | JDK 1.8 default | `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64` |
| Slow party ranking / stock alerts | nested `findAll` (N+1, O(n²+)) | load once, group in memory (`InventoryRepository.findAllWithProducts` was unused and removed in 04785c8) |
| `@CacheEvict`/`@Transactional` on a method "does nothing" | called from inside the same bean: Spring proxy skipped | call through another bean, or evict explicitly (`TransactionSynchronization.afterCommit` + `CacheManager`) |
| One firm sees another firm's cached result | `@Cacheable` without tenant in the key | key on `TenantContext.getUserId()` |
| Journal debits an advance account nobody credited | party-level cash payment posted to party ledger | advances go to Customer/Supplier Advances (fixed 2026-12-24) |
| Lost update on party balance under concurrent edits | no row lock | `PartyRepository.findByIdForUpdate` first |
| At start: "a restore did not finish", or the app does not start or data is missing after a restore that was cut off | the app stopped while a full restore ran; the data from before is in `backups/before-restore-<time>.sql` beside `data/` | stop the app, move `data/` away, then `java -cp ~/.m2/repository/com/h2database/h2/2.2.224/h2-2.2.224.jar org.h2.tools.RunScript -url jdbc:h2:file:./data/tradingdb -user sa -script <that file>` (`-password` when DB_PASSWORD is set), start the app, move the .sql file away (tried 2027-01-02); on a PC without Maven the H2 jar is inside the app's jar, `BOOT-INF/lib/` |
| A page's buttons do nothing, its script is not loaded | static files are served only under `/static/**` (`spring.mvc.static-path-pattern`); `/js/...` gives 404 | `@{/static/js/...}`; RP-01 checks it on every page |
| Bill import says "Firm GSTIN required" | Settings, Your firm has no GSTIN | fill `/settings` GST number |
| Bill import reads a line, party or number wrongly | a heading word or layout the reader does not know | add the layout to `BillLayoutsTest` with made-up data first, then the word to `BillTable.ROLES`/`WORDS` or the label in `BillTextParser` |
| Thymeleaf: an alert never shows although its value is there | `th:if` runs before `th:with` on the same tag | put `th:with` on a tag around it |
| `LazyInitializationException` on a page | the template calls a method that reads `lineItems` (OSIV is off) | use loaded fields only |
| A firm's export/backup holds other firms' rows or `app_user` | raw JDBC (`CSVWRITE`, `SELECT *`, native SQL) ignores Hibernate `@TenantId` | firm data: `DataPortabilityService.exportFirmCsvBundle(ownerId)` (filters `OWNER_USER_ID`); full DB only for tenant -1 (admin). Fixed in `BackupSchedulerService.doBackup` 2026-12-26; guard `BackupSchedulerTenantIsolationTest` |
| Global ADMIN on `/admin/firms/{id}/users` sees no granted capability; save gives HTTP 500 | ADMIN tenant was -1, `user_capability` is `@TenantId` | `TenantInterceptor.managedFirmId`; guard `AdminFirmUserCapabilityTest` (fixed 2027-01-01) |
| Flash error never shows on a page (silent) | page had no local `${error}` block and layout rendered the unused key `flashError` | layout renders `${error}`/`${warning}` centrally; GlobalExceptionHandler maps recoverable exceptions → flash + redirect back (fixed 2027-01-01) |
| Year stays locked (or open) after a restore until the app restarts | cached closed years of the replaced data | `DataPortabilityService` clears all caches after a restore (2027-01-01) |
| A page shows a payment or expense on the day it was typed | `dateCreated` used instead of the event's own date | use `paymentDate`, `expenseDate`, `transactionDate` (party ledger and search fixed 2027-01-01) |
| "Closed" is reported but the year is not locked | lock known only from bills, expenses, income | vouchers carry `closed_at` too; `FinancialYearService.financialYearStates` (2027-01-01) |
| "Something went wrong" when two people save at once | rows locked in a different order (H2 "Deadlock detected") | lock in id order, see `TransactionService.recalculateInventoriesAndBalances` |
| A page breaks off in the middle, browser keeps loading, status is 200 | `T(java.text...)` in a template: Thymeleaf 3.1 refuses most Java classes, and part of the page is already sent | look for `Access is forbidden for type` in the log; use plain sums, `#numbers` or `@inr.fmt` (bill page with an attached file, 2027-01-02) |
| The error page itself breaks off ("cannot convert null to boolean") | `and`/`!` on `canEdit`, `isAdmin`: the error page does not get the attributes of `TemplateContextAdvice` | compare with `== true` / `!= true` in `layout.html` (2027-01-02) |
| `*{type.name()}` fails in a form, "name() cannot be found on String" | inside `th:object` a field is already text | use `${transaction.type.name()}` (2027-01-02) |
