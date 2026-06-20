# Trading App - Complete Business Logic Summary

## 📦 Inventory Management
- **Full Recalculation Always**: Inventory is never updated incrementally; always recalculated from scratch using `openingStock + purchases - sales` after any transaction change
- **Weighted Average Pricing**: Average price calculated as `(openingValue + purchaseValue) / (openingQty + purchaseQty)` where `value = quantity × rate`
- **Stock Validation**: Sales blocked if requested quantity > available stock (`availableForNewSale()` or `availableForEditSale()`)
- **Purchase Protection**: Cannot reduce purchase quantity below current sales level (prevents negative stock)
- **Zero Floor**: Net quantity never goes below zero (stockouts prevented)
- **Single Source of Truth**: `InventoryService` is authoritative for all stock queries

## 💰 Transaction Processing
- **Core Validation**: Quantity and rate must be > 0; initial payment cannot exceed transaction amount
- **Payment Sequence**: 
  1. Initial payment (CASH with account)
  2. Advance payment (applies against advanceBalance)
  3. Additional payments (CASH/CHEQUE/ONLINE/BANK_TRANSFER against due amount)
- **Advance Payment Rules**:
  - Only one ADVANCE payment per transaction
  - SALE consumes positive advanceBalance (party pays us advance)
  - PURCHASE consumes negative advanceBalance (we pay party advance)
  - Amount limited by usable advance and remaining due
- **Type Change Protection**: Blocked when advance payment exists (maintains consistency)
- **Party/Product Changes**: 
  - Party change: reverse advance from old party, apply to new party
  - Product change: recalculate inventory for both old and new products
- **Payment State**: Calculated automatically via `@PrePersist`/`@PreUpdate` hooks (never set directly)
  - `paidAmount` = sum of all payments
  - `dueAmount` = amount - paidAmount  
  - `fullyPaid` = paidAmount >= amount

## 👥 Party & Balance Management
- **Balance Separation**:
  - `currentBalance`: Unpaid transaction dues + opening balance (positive = party owes us)
  - `advanceBalance`: Cash advance payments (separate from currentBalance)
- **Opening Balance Handling**:
  - Recorded as CashPayment with `paymentMode="OPENING"`
  - Not tied to any cash/bank account (doesn't affect live cash position)
  - Sign convention: Positive = party owes us (they paid us advance), Negative = we owe them
  - Flows into party calculations via `recalculatePartyBalance()`
- **Balance Calculations**:
  - **SUPPLIER**: `currentBalance = -purchaseDue`
  - **BUYER**: `currentBalance = saleDue`  
  - **BOTH**: `currentBalance = saleDue - purchaseDue`
  - **advanceBalance**: Increased when we receive advance, decreased when we give advance
- **Ledger Generation**: Combines CashPayments (opening+advance) and Transactions with proper debit/credit columns based on type/paymentMode

## ⚡ Cash Payment Mechanics
- **Direct Cash Advance** (isUsage=false):
  - SALE: `advanceBalance += amount` (party paid us)
  - PURCHASE: `advanceBalance -= amount` (we paid party)
- **Advance Usage** (isUsage=true, isReversal=false):
  - PURCHASE: `advanceBalance += amount` (we consume their advance)
  - SALE: `advanceBalance -= amount` (they consume our advance)
- **Advance Reversal** (isUsage=true, isReversal=true): Opposite of usage
- **Available Advance Calculation**:
  - New transaction: usable advance based on type and current advanceBalance
  - Edit transaction: factors in existing advance already applied
  - Returns both total usable and maximum allowed for transaction

## 🏦 Account Management
- **Account Types**: CASH (Cash in Hand) and BANK (bank name)
- **Balance Calculation**: 
  ```
  liveBalance = openingBalance 
                + cashReceived (party pays us into this account)
                - cashPaid (we pay party from this account)
                + paymentHistoryReceived (transaction payments into account)
                - paymentHistoryPaid (transaction payments from account)
                - expenseSum (expenses debited from account)
  ```
- **Default Cash Account**: Used for transaction initial payments when no account specified
- **Account Sorting**: CASH accounts first, then BANK, then by name
- **Dashboard Summary**: Provides cash total, bank total, grand total, and detailed account lists

## 📊 Reporting & Expenses
- **ReportService**: Provides date-range reporting and daily ledger generation
- **ExpenseService**: Tracks expenses linked to accounts (account required for expense creation)
- **AccountService**: Manages payment/receipt accounts used in transactions and expenses
- **FirmSettingsService**: Manages company settings including financial year start

## 🔑 Key Business Rules
1. **Inventory**: Full recalculation from opening stock + transactions (never incremental)
2. **Payment State**: Always derived from actual payment records (entity lifecycle hooks)
3. **Advance/Due Separation**: Advance balance tracks cash advances; current balance tracks transaction dues
4. **Opening Balance**: Becomes advance payment (no account linkage); universal sign: positive = party owes us
5. **Database**: `ddl-auto=create-drop` means schema rebuilds on every restart
6. **Controller Layer**: Pure HTTP routing (zero business logic, zero repository access)
7. **Transactional Boundaries**: Service methods ensure data consistency
8. **Validation**: All business rules enforced in service layer (not controllers)

## 🏗️ Service Layer Responsibilities
- **InventoryService**: Stock calculations, full recalculation, availability queries
- **TransactionService**: Create/update transactions, payment handling, advance application
- **PartyService**: Balance calculations, ledger/summary generation, opening balance handling
- **CashPaymentService**: Advance balance adjustments, available advance calculations
- **ReportService**: Date-range reporting, daily ledger
- **AccountService**: Payment account management, balance computation, default cash account
- **ExpenseService**: Expense tracking and reporting
- **FirmSettingsService**: Company configuration management

## 🔄 Entity Lifecycle
- **Transaction**: `@PrePersist`/`@PreUpdate` hooks calculate payment state from payment history
- **CashPayment**: No special hooks; advance balance adjustments handled in service layer
- **Party**: Balance recalculated after transaction/cash payment changes
- **Product**: Simple CRUD; inventory work delegated to InventoryService
- **Inventory**: Updated only through service methods (never direct manipulation)
- **Expense**: Simple CRUD with account linkage requirement
- **Account**: Simple CRUD for payment/receipt accounts with balance computation
- **FirmSettings**: Singleton entity for company configuration

## 🖥️ Controller Layer
- **WebController**: 
  - Pure routing: request → service method → template
  - Zero business logic
  - Zero direct repository access
  - Form data binding and validation delegation to services
- **PartyController**: Empty (removed - all party routes handled in WebController)

This architecture ensures clean separation of concerns with all business logic centralized in the service layer, making the system maintainable, testable, and consistent.