# Routes (checked 2026-12-24, rows for reports, expenses, income, transfers 2027-01-01; refresh: grep `@(Get|Post)Mapping` in `controller/`)
Template name usually equals the route noun (`/parties/new` → `party-form.html`). All pages extend `layout.html`.

| Controller | Base | Endpoints |
|---|---|---|
| DashboardController | | GET `/` (firm dashboard; ADMIN sees admin view) |
| LoginController | | GET `/login` |
| PartyController | `/parties` | GET list, `/new`, `/{id}/edit`, `/{id}/history`, `/{id}/summary`; POST create, `/{id}` |
| PartyReconciliationController | `/parties/{id}/reconciliation` | GET; POST `/adjust` |
| ProductController | `/products` | GET list, `/new`, `/{id}/edit`; POST create, `/{id}`, `/{id}/delete`, `/api` (JSON); GET `/hsn?q=` (JSON, HSN list) |
| InventoryController | `/inventory` | GET |
| TransactionController | `/transactions` | GET list `?type=SALE\|PURCHASE`, `/new?type=&partyId=`, `/{id}/edit`, `/{id}/invoice`; POST create, `/{id}/edit` |
| BillCancellationController | `/transactions` | POST `/{id}/cancel` (FIRM_ADMIN) |
| TransactionPaymentController | `/transactions` | GET/POST `/{id}/add-payment`; POST `/{transactionId}/delete-payment/{paymentId}` |
| TransactionExportController | `/transactions` | GET `/export` |
| BillImportController | `/transactions/import-bill` | GET upload; POST upload; GET `/{draftId}/review`; POST `/{draftId}/commit` |
| CashPaymentController | | GET `/cash-payments?type=RECEIVED\|PAID`, `/cash-payments/new?type=&partyId=`; POST `/cash-payments`, `/cash-payments/{id}/delete` |
| AccountController | | GET `/accounts`, `/accounts/new`, `/accounts/{id}/edit`; POST `/accounts`, `/accounts/{id}`, `/accounts/{id}/deactivate` |
| AccountTransferController | `/transfers` | POST create, `/{transferId}/delete`, `/{transferId}/reconcile`, `/api/bulk-reconcile` |
| LoanController | | GET, POST `/loan-receive`, `/loan-repay` (`?entry=ID` corrects one); POST `/loans/{entry}/delete` (FIRM_ADMIN) |
| ExpenseController | | GET `/expenses`, `/expenses/new`; POST `/expenses`, `/expenses/{id}`, `/expenses/{id}/delete` |
| IncomeController | | GET `/income`, `/income/new`; POST `/income`, `/income/{id}`, `/income/{id}/delete` |
| AssetController | | GET `/assets`, `/assets/new`, `/assets/{id}/edit`; POST `/assets`, `/assets/{id}`, `/assets/{id}/delete`, `/assets/{id}/dispose`, `/assets/record-depreciation` |
| LedgerReportController | | GET `/pnl`, `/balance-sheet`, `/trial-balance`, `/day-book`, `/account-ledger/{id}` |
| StatementExportController | | GET the same five + `/export` (CSV with Tally names). Every `/*/export` needs `CAP_EXPORT` (SecurityConfig) |
| CreditDebitNoteController | `/credit-debit-notes` | GET list, `/new`; POST create |
| ReportController | `/reports` | GET |
| DailyLedgerController | | GET `/daily-ledger`, `/daily-ledger/export` |
| ReconciliationController | `/reconciliation` | GET `?account=`; POST `/import`, `/remove-last`, `/{id}/match`, `/{id}/aside`, `/{id}/reopen` |
| SearchController | `/search` | GET |
| DocumentController | `/documents` | POST `/upload`, `/{id}/delete`; GET `/{id}/view`, `/{id}/download` |
| SettingsController | `/settings` | GET; POST (firm settings); POST `/close-fy` (close a financial year) |
| BackupController | | GET `/backup`, `/backup/download`, `/admin/users/{id}/backup`; POST `/admin/users/{id}/import` |
| AdminController | `/admin` | GET `/data`, `/backup`, `/backup/csv`, `/backup/compressed`, `/backup-file`, `/accounting/reconciliation`; POST `/backup-now`, `/backup-file/delete`, `/schedule`, `/restore/validate`, `/restore/csv`, `/accounting/backfill` |
| AdminUserController | `/admin/users` | GET list, `/new`, `/{id}/change-password`; POST create, `/{id}/change-password`, `/{id}/delete` |
| FirmUserController | `/firm/users` | GET list, `/new`, `/{id}/edit`; POST create, `/{id}/update`, `/{id}/deactivate`, `/{id}/activate`, `/{id}/reset-password`, `/{id}/delete` (FIRM_ADMIN owner only, CAP_MANAGE_USERS) |
| SelfServiceController | `/me` | GET `/change-password`; POST `/change-password` (any authenticated user) |
| AjaxController | `/api` | GET `/parties/{id}/advance-balance`, `/parties/{id}/available-advance`, `/products/{id}/stock`, `/transactions/{transactionId}/stock` |
| WellKnownController | | GET `/.well-known/**` (real mapping, not log suppression) |
| GlobalExceptionHandler, TemplateContextAdvice | | error page; adds `currentUsername`, `isAdmin`, `isFirmAdmin`, `canEdit`, `canDelete`, `canExport`, `canBackupRestore`, `canImportBill`, `canManageUsers`, `menuPath`, `menuType` to every model but the error page |
