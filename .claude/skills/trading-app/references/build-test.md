# Build, run, test (checked 2026-12-24)

## JDK trap
Default `java` on this machine is 1.8 → Maven fails with `invalid flag: --release`. Always set JDK 17:
```
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
```
(`.idea/misc.xml` still says corretto-1.8; ignore it.)

## Commands (from repo root)
| Need | Command |
|---|---|
| Compile | `./mvnw -q -o compile` |
| All tests | `./mvnw -q -o test` (offline works; about 1-2 min) |
| One class | `./mvnw -q -o test -Dtest=GstCalculatorTest` |
| Stale-class check | `./mvnw -o verify` runs `scripts/check-stale-classes.sh` (phantom `.class` after rename/move → ConflictingBeanDefinition); fix with `./mvnw clean` |
| Run app | `./mvnw spring-boot:run` → http://127.0.0.1:8080 (stop it by its own PID when done) |
| Results | `target/surefire-reports/*.txt` |
Project rules: run tests after every code change; build must pass before a commit; keep files under 500 lines.

## Baseline (2026-12-28, 04785c8; same counts at f8deee8)
214 run · 0 failures · 4 errors · 2 skipped (2026-12-24 before the fixes: 184 / 4 / 11). A change is clean when it adds no new failure/error.
| Test | State | Why |
|---|---|---|
| `AtomicDualWriteAuditTest` (3) | error | scaffold from 5069d30: passes `PartyDTO` where `Party` expected; runs without `TenantContext` (tenant 1 != -1) |
| `IntensiveBusinessLogicTest.testCreateTransactionWithInitialPaymentAtCreation` | error | "Chart account 'Purchases' not seeded" — journal is fail-hard since a7033b6 and this test does not seed the chart |
| `SampleInvoicesParseTest` (2 of 4, local-only file, git-ignored since 2026-12-25: holds real bill values) | skipped | parser picks firm name / wrong invoice number on 2 real PDFs |

## Test map
| Area | Tests (`src/test/groovy/com/trading/app/`) |
|---|---|
| End-to-end business rules | `BusinessLogicVerificationTest`, `DeepBusinessLogicValidationTest`, `IntensiveBusinessLogicTest`, `ComprehensiveIntegrationTest` |
| Journal / chart | `service/JournalServiceTest`, `service/ChartOfAccountsSeederTest`, `AtomicDualWriteAuditTest`, `service/AccountingReportServiceTest`, `service/AdvanceJournalTest` |
| Financial year close | `service/FinancialYearCloseTest` (real FIRM `User` + SecurityContext, because `requireFirmOwner` checks it) |
| GST / invoice | `service/GstCalculatorTest`, `entity/TransactionGstRulesTest`, `entity/TransactionInvoiceEligibilityTest`, `InvoiceEligibilityIntegrationTest`, `entity/TransactionDiscountTest`, `AmountInWordsTest` |
| Balances / advances | `service/AdvanceBalanceCalculatorTest`, `service/BalanceCalculatorTest` |
| Bill import | `service/BillTextParserTest`, `service/BillImportServiceTest`, `service/SampleInvoicesParseTest` (needs `src/test/resources/bill-samples/`, real bills, git-ignored) |
| Backup / export | `BackupSchedulerTest`, `DataPortabilityFKIntegrityTest`, `DataPortabilityRoundTripTest`, `CsvBundleExportTest` |
| Assets | `entity/AssetValueAtTest` |
Tests use in-memory H2 with `create-drop` (`src/test/resources/application.properties`), never `./data/tradingdb`.

## Test-writing rules learned here
- `@Formula` fields (computed paid amounts) are stale in a `@Transactional` test after saving a related row: `flush()` then `entityManager.evict(entity)` before re-reading.
- Set `TenantContext.setUserId(firmUser.id)` in setup and `TenantContext.clear()` in teardown, or inserts fail on the tenant id.
- Seed the chart of accounts for the test firm (`ChartOfAccountsSeeder.ensureSeededForCurrentTenant`) before posting any money event.
- Class-level `@Transactional` test: the session opens before `@BeforeEach`, so set `TenantContext` in a static `@BeforeAll`.
- Reassign `x = repository.save(x)`; compare money with `compareTo` (0.0 vs 0.00 differ in `equals`).
- `spring-security-test` is not a dependency; for MVC render checks use `@AutoConfigureMockMvc(addFilters = false)`.
- To prove a test guards a fix, run it once against `git show HEAD:<file>` (back up your version first).
- To prove an HTML5 validation bug, read DOM state (`input.validity`, `form.reportValidity()`) with Playwright rather than trusting a screenshot.
