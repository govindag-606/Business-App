# Routes (checked 2026-12-24; refresh: grep `@(Get|Post)Mapping` in `controller/`)
Template name usually equals the route noun (`/parties/new` → `party-form.html`). All pages extend `layout.html`.

| Controller | Base | Endpoints |
|---|---|---|
| DashboardController | | GET `/` (firm dashboard; ADMIN sees admin view) |
| LoginController | | GET `/login` |
| PartyController | `/parties` | GET list, `/new`, `/{id}/edit`, `/{id}/history`, `/{id}/summary`; POST create, `/{id}` |
| PartyReconciliationController | `/parties/{id}/reconciliation` | GET; POST `/adjust` |
| ProductController | `/products` | GET list, `/new`, `/{id}/edit`, `/{id}/delete`; POST create, `/{id}`, `/api` (JSON) |
| InventoryController | `/inventory` | GET |
| TransactionController | `/transactions` | GET list, `/new`, `/{id}/edit`, `/{id}/invoice`; POST create, `/{id}/edit` |
| TransactionPaymentController | `/transactions` | GET/POST `/{id}/add-payment`; GET `/{transactionId}/delete-payment/{paymentId}`; POST `/{id}/clear-payments` |
| TransactionExportController | `/transactions` | GET `/export` |
| BillImportController | `/transactions/import-bill` | GET upload; POST upload; GET `/{draftId}/review`; POST `/{draftId}/commit` |
| CashPaymentController | | GET `/cash-payments`, `/cash-payments/new`; POST `/cash-payments` |
| AccountController | | GET `/accounts`, `/accounts/new`, `/accounts/{id}/edit`; POST `/accounts`, `/accounts/{id}`, `/accounts/{id}/deactivate` |
| AccountTransferController | `/transfers` | POST create, `/{transferId}/reconcile`, `/api/bulk-reconcile` |
| LoanRepaymentController | `/loan-repay` | GET; POST |
| ExpenseController | | GET `/expenses`, `/expenses/new`, `/expenses/{id}/delete`; POST `/expenses` |
| IncomeController | | GET `/income`, `/income/new`, `/income/{id}/delete`; POST `/income` |
| AssetController | | GET `/assets`, `/assets/new`, `/assets/{id}/edit`; POST `/assets`, `/assets/{id}`, `/assets/{id}/delete`, `/assets/{id}/dispose`, `/assets/record-depreciation` |
| LedgerReportController | | GET `/pnl`, `/balance-sheet`, `/trial-balance`, `/day-book`, `/account-ledger/{id}` |
| ReportController | `/reports` | GET |
| DailyLedgerController | | GET `/daily-ledger`, `/daily-ledger/export` |
| ReconciliationController | `/reconciliation` | GET, `/import`; POST `/import`, `/{id}/match`, `/{id}/unmatched`, `/{id}/ambiguous`, `/{id}/override` |
| SearchController | `/search` | GET |
| DocumentController | `/documents` | POST `/upload`, `/{id}/delete`; GET `/{id}/view`, `/{id}/download` |
| SettingsController | `/settings` | GET; POST (firm settings); POST `/close-fy` (close a financial year) |
| BackupController | | GET `/backup`, `/backup/download`, `/admin/users/{id}/backup`; POST `/admin/users/{id}/import` |
| AdminController | `/admin` | GET `/data`, `/backup`, `/backup/csv`, `/backup/compressed`, `/backup-file`, `/accounting/reconciliation`; POST `/backup-now`, `/backup-file/delete`, `/schedule`, `/restore/validate`, `/restore/csv`, `/accounting/backfill` |
| AdminUserController | `/admin/users` | GET list, `/new`, `/{id}/change-password`; POST create, `/{id}/change-password`, `/{id}/delete` |
| AjaxController | `/api` | GET `/parties/{id}/advance-balance`, `/parties/{id}/available-advance`, `/products/{id}/stock`, `/transactions/{transactionId}/stock` |
| WellKnownController | | GET `/.well-known/**` (real mapping, not log suppression) |
| GlobalExceptionHandler, TemplateContextAdvice | | error page; adds `currentUsername`, `isAdmin` to every model |

Note: some deletes are GET links (`/expenses/{id}/delete`, `/income/{id}/delete`, `/products/{id}/delete`, `delete-payment`), which works only because CSRF is off.
