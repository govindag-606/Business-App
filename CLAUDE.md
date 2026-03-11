# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Run Commands

```bash
# Run the application (port 8080)
./mvnw spring-boot:run

# Build JAR
./mvnw clean package

# Run tests
./mvnw test

# Run a single test class
./mvnw test -Dtest=ClassName

# Clean build
./mvnw clean install
```

App runs at `http://localhost:8080/`. H2 console at `http://localhost:8080/h2-console` (user: `sa`, empty password).

## Technology Stack

- **Language:** Groovy 3.0.21 (all components) + Java 8 (main class only)
- **Framework:** Spring Boot 2.7.18
- **Database:** H2 embedded, file-based (`./data/tradingdb.mv.db`)
- **ORM:** Spring Data JPA / Hibernate (`ddl-auto=create-drop` — schema rebuilds on every start)
- **Views:** Thymeleaf templates
- **Build:** Maven with wrapper

## Architecture

Layered: `Controller → Service → Repository → Entity`

### Key Entities

- **Party** — Suppliers/buyers with `currentBalance` (transaction dues) and `advanceBalance` (advance cash) tracked separately
- **Transaction** — Purchase or sale with partial payment support; `paidAmount`, `dueAmount`, `fullyPaid` computed via lifecycle hooks
- **PaymentHistory** — Individual payments made against a Transaction
- **CashPayment** — Standalone advance/credit payments (not tied to a specific transaction)
- **Inventory** — Per-product stock with weighted average price, updated on each transaction

### Service Layer (all business logic lives here)

- **InventoryService.groovy** — Single source of truth for stock. Always does full recalculation (`recalculate(product)`) after any transaction change — never incremental. Also provides `availableForNewSale()`, `availableForEditSale()`, and `stockInfoForEdit()` for the UI/API.
- **TransactionService.groovy** — Transaction create/update (single `updateTransaction` method), `addPaymentToTransaction`, `deletePayment`, `clearAllPayments`. Advance balance adjustments are made inside payment methods — not in the controller.
- **PartyService.groovy** — `createParty`, `updateParty`, `getPartySummary`, `getPartyLedger`, `calculateNetPosition`, `recalculatePartyBalance`. Opening balance flows into `currentBalance` via `recalculatePartyBalance`.
- **CashPaymentService.groovy** — `createCashPayment`, `calculateAvailableAdvance`, `adjustAdvanceBalance`. PURCHASE vs SALE affect advance balance in opposite directions.
- **ProductService.groovy** — Product CRUD, delegates all inventory work to `InventoryService`.
- **ReportService.groovy** — Date-range reporting and daily ledger.

### Controllers

- **WebController.groovy** — Only HTTP routing: parses request → calls one service method → passes result to template. Zero repository access, zero business logic.
- **PartyController.groovy** — Empty (removed; all party routes in WebController).

### Important Business Rules

1. **Inventory is always fully recalculated** — `InventoryService.recalculate(product)` is called after every transaction save/update. Uses `openingStock + purchases - sales` for net quantity and weighted average price.
2. **Advance vs due balance are separate.** `advanceBalance` tracks cash advance payments; `currentBalance` tracks unpaid transaction dues + opening balance.
3. **Opening balance sign convention:** positive = party owes us, negative = we owe them. Flows into `currentBalance` via `recalculatePartyBalance()`.
4. **`ddl-auto=create-drop` means the database is wiped on each restart.**
5. **Transaction payment state** (`paidAmount`, `dueAmount`, `fullyPaid`) is calculated in the `Transaction` entity's `@PrePersist`/`@PreUpdate` hooks — don't set these directly.