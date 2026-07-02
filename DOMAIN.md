# Trading App — Domain Boundaries

## Party Subdomain
**What it does:** Manages buyers/suppliers and their account balances.

- **Entities:** Party, CashPayment (opening balance stored here for audit)
- **Services:** PartyService, PartyBalanceService
- **Key Methods:**
  - `Party.canAcceptMoreAdvance(amount)` — Checks if advance limit allows this payment
  - `PartyService.createParty()` — Stores opening balance as CashPayment record (not on Party field)
  - `PartyBalanceService.recalculateBalance()` — Recomputes currentBalance from all transactions
- **Invariants:**
  - `advanceReceived >= 0` and `advanceGiven >= 0` (split non-negative, not signed)
  - `currentBalance = sum(transaction.amount)` — Must match transaction ledger
  - `advanceLimit = 0` means unlimited; `advanceLimit > 0` is the cap
- **Constraints:**
  - Cannot reuse deleted party usernames
  - Soft-delete via `active = false` (row stays in DB)

---

## Transactions Subdomain
**What it does:** Records buy/sell transactions and tracks payments.

- **Entities:** Transaction, PaymentHistory
- **Services:** TransactionService, PaymentService
- **Key Methods:**
  - `TransactionService.createTransaction()` — Validates party type, calculates amount, updates inventory
  - `PaymentService.applyPayment()` — Adds payment entry, updates dueAmount via @Formula
  - `TransactionService.reverse()` — Reverses txn, returns inventory, clears payments
- **Invariants:**
  - `type = PURCHASE` requires party.type = SUPPLIER or BOTH
  - `type = SALE` requires party.type = BUYER or BOTH
  - `status = CANCELLED` or `status = REVERSED` cannot accept new payments
  - `transactionCategory = CASH_ONLY` requires `type = SALE` (no purchase-only cash)
  - `dueAmount = amount - paidAmount` (always fresh via @Formula)
  - Cannot modify once payments applied
- **Constraints:**
  - quantity and rate must be > 0
  - invoiceNumber must be unique per party per month (optional)

---

## Advance Ledger Subdomain
**What it does:** Tracks advance cash received from buyers and owed to suppliers.

- **Entities:** CashPayment (paymentMode = ADVANCE), Party (advanceReceived, advanceGiven)
- **Services:** AdvanceService, AdvanceBalanceCalculator, AdvanceRefundService
- **Key Methods:**
  - `AdvanceBalanceCalculator.calculateUsableAdvance()` — Sum of unconsumed advances by party
  - `AdvanceService.consumeForTransaction()` — Marks advance as used in PURCHASE transaction
  - `AdvanceRefundService.refund()` — Creates refund record, updates advanceReceived
- **Invariants:**
  - `advanceReceived = sum(CashPayment where paymentMode=ADVANCE and type=RECEIVED)`
  - `advanceGiven = sum(CashPayment where paymentMode=ADVANCE and type=GIVEN)`
  - Consumed advance = sum(PaymentHistory where paymentMode=ADVANCE and txn.type=PURCHASE)
  - Cannot consume more advance than received (usable > 0 check)
  - Advance limit enforced: `usableAdvance + amount <= advanceLimit`
- **Constraints:**
  - Refund amount must be <= advanceReceived
  - Cannot apply advance to PURCHASE with non-SUPPLIER party type

---

## Accounts Subdomain
**What it does:** Manages bank/cash accounts and reconciliation with bank statements.

- **Entities:** Account, TransactionReconciliation
- **Services:** AccountService, ReconciliationService, BankStatementParser
- **Key Methods:**
  - `AccountService.createAccount()` — One CASH account max (business rule)
  - `ReconciliationService.reconcile()` — Matches txn payments to bank statement
  - `BankStatementParser.parse()` — Reads bank CSV, detects unreconciled payments
- **Invariants:**
  - Only one CASH account allowed per tenant
  - BANK account requires ifscCode and accountNumber
  - Reconciliation status: PENDING, MATCHED, or MISMATCHED
- **Constraints:**
  - Account name must be unique per type (CASH)
  - Cannot delete account if active transactions reference it

---

## Inventory Subdomain
**What it does:** Tracks product stock levels.

- **Entities:** Inventory, Product
- **Services:** InventoryService, ProductService
- **Key Methods:**
  - `InventoryService.initialize()` — Creates inventory row for new product
  - `InventoryService.addStock()` — Increases qty on SALE (we gain stock)
  - `InventoryService.removeStock()` — Decreases qty on PURCHASE (we use stock)
  - `InventoryService.recalculate()` — Recomputes qty from all transactions
- **Invariants:**
  - Inventory quantity >= 0 (no negative stock)
  - One inventory record per product per tenant
  - `quantity = sum(transaction.quantity where type=SALE) - sum(where type=PURCHASE)`
- **Constraints:**
  - Product unit (KG, LITRE, BOX, etc.) is immutable after first transaction

---

## Settings Subdomain
**What it does:** Stores tenant-level config and features.

- **Entities:** FirmSettings
- **Services:** FirmSettingsService
- **Key Methods:**
  - `FirmSettingsService.get()` — Loads tenant config (theme, currency, decimal places)
  - `FirmSettingsService.update()` — Updates settings, clears cache
- **Invariants:**
  - One settings record per tenant
  - decimalPlaces = 2 for INR (immutable after data entry)

---

## Authorization Rules

| Role | Can Access |
|------|-----------|
| **FIRM** | Own tenant data only (filtered by ownerUserId) |
| **ADMIN** | All tenants (ownerUserId = -1L, no filtering) |

- FIRM role: username/password login, scoped to own party/txn/account data
- ADMIN role: Can create FIRM users, view all data, manage backups

---

## Key Invariants (Business Rules)

1. **Cash Flow:** `Party.currentBalance = sum(Transaction.amount) per party` — Recalculated after each payment
2. **Advance Limits:** `usableAdvance + newAdvance <= advanceLimit OR advanceLimit = 0` (unlimited)
3. **Payment Modes:** CASH, CHEQUE, ONLINE, BANK_TRANSFER, or ADVANCE
4. **Opening Balance:** Stored as CashPayment record, not Party field (enables audit trail)
5. **Transaction Reversals:** Restore inventory, clear payments, revert balance — atomic per txn
6. **Soft Delete:** Parties/Products marked inactive, not deleted (preserve FK integrity)
7. **Concurrency:** Pessimistic write locks on Party & Transaction during balance updates
8. **Multi-Tenant Isolation:** Row-level filtering via @TenantId; one tenant cannot see another's data

---

## Service Dependencies (Call Graph)

```
TransactionController
  ├─→ TransactionService (create, reverse, edit, list)
  │    ├─→ PartyRepository (pessimistic lock)
  │    ├─→ ProductService (validate product)
  │    ├─→ InventoryService (add/remove stock)
  │    ├─→ PaymentService (init payment state)
  │    └─→ InputValidator (validate inputs)
  │
  ├─→ PartyService (CRUD, balance)
  │    ├─→ CashPaymentService (store opening balance)
  │    ├─→ PartyBalanceService (recalc balance)
  │    └─→ InputValidator
  │
  └─→ PaymentService (apply payment)
       ├─→ AdvanceService (consume advance)
       ├─→ BalanceCalculator (update party balance)
       └─→ AdvanceBalanceCalculator (track usable advance)
```

---

## Data Flow Example: Create Transaction

```
1. User submits TransactionForm (party, product, qty, rate)
   ↓
2. TransactionController.create() calls InputValidator.validateParty()
   ↓
3. TransactionService.createTransaction()
   a. Validate party type matches txn type (PURCHASE → SUPPLIER)
   b. Lock Party row (pessimistic write)
   c. Save Transaction
   d. InventoryService.removeStock() (PURCHASE) or .addStock() (SALE)
   e. PaymentService.initPayment() — dueAmount = amount
   f. Unlock Party
   ↓
4. PartyBalanceService.recalculateBalance() — currentBalance += amount
   ↓
5. Redirect to /transactions with success flash message
```

---

## FAQ

**Q: Why is opening balance a CashPayment, not a Party field?**  
A: Audit trail. Every movement (opening balance, advance refund, etc.) is recorded as a CashPayment entry. Enables "where did this balance come from?" queries.

**Q: Why pessimistic locks?**  
A: Party.currentBalance is read and modified. Without locks, concurrent payments cause lost updates (payment A reads balance 100, payment B reads balance 100, both add 50, balance ends up 150 not 200).

**Q: What's advanceReceived vs advanceGiven?**  
A: Advances are not signed. advanceReceived = cash paid upfront by BUYER. advanceGiven = cash we promised but not yet sent to SUPPLIER. Simpler to reason about than signed values.

**Q: Can I delete a transaction?**  
A: No. Only reverse (undo) via TransactionService.reverse(). Reversal creates an offsetting transaction for audit trail.
