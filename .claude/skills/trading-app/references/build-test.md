# Build, run, test (checked 2027-01-01)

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
| End-to-end dry run (211 cases, 2-4 min) | `./mvnw -o test -Dtest=EndToEndDryRunTest`; some cases: `-Ddry.only=TE-01,PM-08`; result in `target/dry-run-report.txt` |
| Stale-class check | `./mvnw -o verify` runs `scripts/check-stale-classes.sh` (phantom `.class` after rename/move → ConflictingBeanDefinition); fix with `./mvnw clean` |
| Run app | `./mvnw spring-boot:run` → http://127.0.0.1:8080 (stop it by its own PID when done) |
| Results | `target/surefire-reports/*.txt` |
Project rules: run tests after every code change; build must pass before a commit; keep files under 500 lines.

## Baseline (2027-01-01, 71c955d)
218 run · 0 failures · 0 errors · 2 skipped, plus the dry run: 211 cases, 0 failed, 1 waiting for the owner (CN-07). A change is clean when it adds no new failure/error.
The 2 skipped are in `SampleInvoicesParseTest` (local-only, real bill values, git-ignored): the parser picks the firm's name / a wrong invoice number on 2 real PDFs.

## Test map
| Area | Tests (`src/test/groovy/com/trading/app/`) |
|---|---|
| Everything through the real screens, books checked after each case | `dryrun/EndToEndDryRunTest` (plan `docs/end-to-end-test-cases.txt`, results page `docs/testing/index.html`) |
| Owner words and Tally names, CSV | `service/OwnerAndAccountantViewTest` |
| End-to-end business rules | `BusinessLogicVerificationTest`, `DeepBusinessLogicValidationTest`, `IntensiveBusinessLogicTest`, `ComprehensiveIntegrationTest` |
| Journal / chart | `service/JournalServiceTest`, `service/ChartOfAccountsSeederTest`, `service/AccountingReportServiceTest`, `service/AdvanceJournalTest` |
| Financial year close | `service/FinancialYearCloseTest` (real FIRM `User` + SecurityContext, because `requireFirmOwner` checks it) |
| GST / invoice | `service/GstCalculatorTest`, `entity/TransactionGstRulesTest`, `entity/TransactionInvoiceEligibilityTest`, `InvoiceEligibilityIntegrationTest`, `entity/TransactionDiscountTest`, `AmountInWordsTest` |
| Balances / advances | `service/AdvanceBalanceCalculatorTest`, `service/BalanceCalculatorTest` |
| Bill import | `service/BillTextParserTest`, `service/BillImportServiceTest`, `service/SampleInvoicesParseTest` (needs `src/test/resources/bill-samples/`, real bills, git-ignored) |
| Backup / export | `BackupSchedulerTest`, `DataPortabilityFKIntegrityTest`, `DataPortabilityRoundTripTest`, `CsvBundleExportTest` |
| Assets | `entity/AssetValueAtTest` |
Tests use in-memory H2 with `create-drop` (`src/test/resources/application.properties`), never `./data/tradingdb`; the dry run uses its own in-memory DB built by Flyway (`validate`).
After a full run: add a line under Runs in `docs/testing/index.html` with the commit and `git rev-parse HEAD:src/main`.

## Test-writing rules learned here
- `@Formula` fields (computed paid amounts) are stale in a `@Transactional` test after saving a related row: `flush()` then `entityManager.evict(entity)` before re-reading.
- Set `TenantContext.setUserId(firmUser.id)` in setup and `TenantContext.clear()` in teardown, or inserts fail on the tenant id.
- Seed the chart of accounts for the test firm (`ChartOfAccountsSeeder.ensureSeededForCurrentTenant`) before posting any money event.
- Class-level `@Transactional` test: the session opens before `@BeforeEach`, so set `TenantContext` in a static `@BeforeAll`.
- Reassign `x = repository.save(x)`; compare money with `compareTo` (0.0 vs 0.00 differ in `equals`).
- `spring-security-test` is not a dependency; for MVC render checks use `@AutoConfigureMockMvc(addFilters = false)`.
- To prove a test guards a fix, run it once against `git show HEAD:<file>` (back up your version first).
- To prove an HTML5 validation bug, read DOM state (`input.validity`, `form.reportValidity()`) with Playwright rather than trusting a screenshot.
