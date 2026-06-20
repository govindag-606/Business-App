# Trading App - Complete Business Logic Summary

## Overview
This document summarizes the complete business logic of the Trading App organized by functional areas.

## 1. Inventory Management

### Core Principles
- **Full Recalculation Always**: Inventory is never updated incrementally; always recalculated from scratch using `openingStock + purchases - sales`
- **Weighted Average Pricing**: Average price calculated as `(openingValue + purchaseValue) / (openingQty + purchaseQty)`

### Key Operations
- Product creation with opening stock triggers inventory initialization
- Every transaction (PURCHASE/SALE) triggers full inventory recalculation
- Sale validation checks available stock before allowing transaction
- Edit operations calculate available stock excluding the transaction being edited

### Business Rules
- Net quantity can never go below zero (stockouts prevented)
- Purchase reduction guardrails prevent reducing purchases below current sales levels
- Inventory service is the single source of truth for stock quantities

## 2. Transaction Processing

### Transaction Lifecycle
- Validation: Quantity and rate must be > 0
- Initial payment validation: Cannot exceed transaction amount
- Advance payment application: Applied after initial payment but before payment state update
- Payment state calculation: Done via entity lifecycle hooks (@PrePersist/@PreUpdate)
- Post-save actions: Inventory recalculation and party balance updates

### Payment Handling
- **Initial Payment**: Recorded as CASH payment with account linkage
- **Advance Payment**: Special ADVANCE payment mode that draws from party's advanceBalance
- **Additional Payments**: CASH/CHEQUE/ONLINE/BANK_TRANSFER payments against due amount
- **Payment Validation**: 
  - Advance payments limited to usable advance balance and remaining due
  - Non-advance payments require account selection
  - Only one advance payment allowed per transaction

### Transaction Updates
- Type changes blocked when advance payment exists (to maintain consistency)
- Party changes handled by reversing advance from old party then applying to new party
- Product changes trigger inventory recalculation for both old and new products
- Payment reconciliation prevents overpayment by bounding initial payment against other payments

## 3. Party & Balance Management

### Balance Separation
- **currentBalance**: Tracks unpaid transaction dues + opening balance (positive = party owes us)
- **advanceBalance**: Tracks cash advance payments (separate from currentBalance)

### Opening Balance Handling
- Recorded as a special CashPayment with paymentMode="OPENING"
- Not tied to any cash/bank account (doesn't affect live cash position)
- Displayed separately in UI but flows into party calculations
- Sign convention: Positive = party owes us (they paid us advance), Negative = we owe them

### Balance Calculations
- **currentBalance**: 
  - SUPPLIER: -purchaseDue (negative because they owe us for purchases)
  - BUYER: +saleDue (positive because they owe us for sales)
  - BOTH: saleDue - purchaseDue
- **advanceBalance**: 
  - Increased when we receive cash advance (party pays us)
  - Decreased when we give cash advance (we pay party)
  - Applied to transactions: SALE consumes positive advance, PURCHASE consumes negative advance

### Ledger Generation
- Combines CashPayments (including opening balance) and Transactions
- Each CashPayment entry shows as debit/credit based on PaymentType
- Each Transaction shows as debit/credit based on type (SALE=debit, PURCHASE=credit)
- Payment sub-entries show advance/cash adjustments against transactions
- Running balance calculated chronologically

## 4. Cash Payment Service

### Advance Balance Mechanics
- **Direct Cash Advance** (isUsage=false):
  - SALE: advanceBalance += amount (party paid us)
  - PURCHASE: advanceBalance -= amount (we paid party)
  
- **Advance Usage** (isUsage=true, isReversal=false):
  - PURCHASE: advanceBalance += amount (we consume their advance)
  - SALE: advanceBalance -= amount (they consume our advance)
  
- **Advance Reversal** (isUsage=true, isReversal=true):
  - Opposite of usage: PURCHASE: advanceBalance -= amount, SALE: advanceBalance += amount

### Available Advance Calculation
- For new transactions: usable advance based on transaction type and current advanceBalance
- For edit transactions: factors in existing advance already applied to transaction
- Returns both total usable advance and maximum allowed for transaction

## 5. Key Business Rules Summary

### Inventory Rules
1. Always full recalculation from opening stock + transactions
2. Weighted average price calculation
3. Stock validation prevents oversales
4. Purchase reduction protection

### Transaction Rules
1. Payment state calculated automatically (never set directly)
2. Advance payments tied to transaction type consistency
3. Initial payments require account selection
4. Only one advance payment per transaction
5. Payment amounts bounded by transaction/due amounts

### Party Balance Rules
1. Advance vs due balances maintained separately
2. Opening balance becomes advance payment (no account linkage)
3. Universal sign convention: positive = party owes us
4. currentBalance derived from transaction dues
5. advanceBalance tracks actual cash advances

### Data Integrity Rules
1. ddl-auto=create-drop means database recreates on each restart
2. All business logic in service layer (controllers are pure routing)
3. Transactional boundaries ensure consistency
4. Lazy loading handled explicitly in service methods

## 6. Service Layer Responsibilities

### InventoryService
- Single source of truth for stock calculations
- Full recalculation after every transaction change
- Stock availability queries for new and edit operations

### TransactionService
- Transaction creation/update with payment handling
- Advance payment application/reversal
- Payment validation and recording
- Inventory and party balance synchronization

### PartyService
- Balance calculations and recalculation
- Ledger and summary generation
- Opening balance handling via CashPayment
- Advance balance queries

### CashPaymentService
- Advance balance adjustments
- Available advance calculations
- Cash payment creation

### ReportService
- Date-range reporting
- Daily ledger generation

## 7. Entity Lifecycle Hooks

### Transaction Entity
- `@PrePersist`/`@PreUpdate`: Calculates paymentState
  - paidAmount = sum of all payments
  - dueAmount = amount - paidAmount
  - fullyPaid = paidAmount >= amount

This ensures payment state is always derived from actual payment records.

## 8. Controller Layer

### WebController
- Pure HTTP routing: request → service method → template
- Zero business logic
- Zero direct repository access
- Form data binding and validation delegation to services

### PartyController
- Empty (removed - all party routes handled in WebController)