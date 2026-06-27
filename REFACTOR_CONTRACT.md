# Refactor Contract — Architecture Cleanup

This is the **shared communication channel** for the multi-agent refactor.
Every execution agent MUST read this file before editing code, and MUST stay
within its assigned file scope to avoid collisions.

Base dir: `/home/rxadmin/Downloads/Downloads2/Trading App`

---

## Objectives

1. **Centralize validation** in `util/InputValidator.groovy`; delete duplicates from controllers and inline service checks (keep entity annotations — they are the persistence guard).
2. **Fix WebController repo leak**: replace `partyRepository.findById(...)` calls inside `WebController` with a `PartyService` method that returns the managed entity.
3. **Split `TransactionService`** into `TransactionService` (lifecycle) + `PaymentService` (payment CRUD) + `AdvanceService` (advance ledger). `TransactionService` becomes a thin facade that delegates so external callers continue to work.

---

## Workstream A — TransactionService Split

**Owner files (exclusive write access):**
- `src/main/groovy/com/trading/app/service/TransactionService.groovy` (modify)
- `src/main/groovy/com/trading/app/service/PaymentService.groovy` (create)
- `src/main/groovy/com/trading/app/service/AdvanceService.groovy` (create)

**MUST NOT TOUCH:** `WebController.groovy`, `PartyService.groovy`, `InputValidator.groovy`.

### A1. Create `AdvanceService.groovy`

Move:
- `applyAdvanceToTransaction(Transaction, BigDecimal)` from `TransactionService.groovy:515-541` — make this `public`.
- Add `reverseAdvanceOnTransaction(Transaction txn, Party party, PaymentHistory advancePayment)` — encapsulates the `advanceBalanceCalculator.adjustAdvanceBalance(party, txn.type, amt, true, true) + partyRepository.save(party)` pattern used at `TransactionService.groovy:208, 336, 366, 414`.

Dependencies needed: `@Autowired AdvanceBalanceCalculator advanceBalanceCalculator`, `@Autowired PartyRepository partyRepository`, `@Autowired PaymentService paymentService` (to delegate `addPaymentRecord` from inside `applyAdvanceToTransaction`).

Do NOT add `@Transactional` to AdvanceService methods — they run inside the caller's transaction.

### A2. Create `PaymentService.groovy`

Move (with `@Transactional`):
- `addPaymentToTransaction(Long, BigDecimal, String, String, String, Long)` from `TransactionService.groovy:252-316`
- `deletePayment(Long, Long)` from `TransactionService.groovy:323-349`
- `clearAllPayments(Long)` from `TransactionService.groovy:356-382`

Move (no `@Transactional`):
- `addPaymentRecord(Transaction, BigDecimal, LocalDate, String, String, String, Account)` from `TransactionService.groovy:501-513`
- The `VALID_PAYMENT_MODES` constant from `TransactionService.groovy:245`

Dependencies: `TransactionRepository`, `PaymentHistoryRepository`, `PartyRepository`, `AccountService`, `BalanceCalculator`, `AdvanceService`.

Inside `addPaymentToTransaction`, when `mode == "ADVANCE"`, delegate to `advanceService.reverseAdvanceOnTransaction`-style helpers rather than reaching into `advanceBalanceCalculator` directly. When deleting/clearing advance payments, also delegate via `advanceService`.

Replace the inline `if (!amount || amount <= 0)` check at the old `TransactionService.groovy:262-263` with `inputValidator.validateAmount(amount)` (inject `InputValidator`). Keep the dueAmount/usableAdvance business checks — they are transaction-specific.

### A3. Slim `TransactionService.groovy`

Keep:
- `createTransaction`, `updateTransaction`, `getAllTransactions`, `getById`, `reverseTransaction`, `cancelTransaction`, `validateStock` (private)

Delete from this file (moved to PaymentService): `addPaymentToTransaction`, `deletePayment`, `clearAllPayments`, `addPaymentRecord`.
Delete from this file (moved to AdvanceService): `applyAdvanceToTransaction`.

Add facade methods (back-compat for any external caller currently calling these on TransactionService):
```groovy
@Autowired PaymentService paymentService
@Autowired AdvanceService advanceService

Transaction addPaymentToTransaction(Long id, BigDecimal amount, String mode = "CASH",
                                    String ref = "", String remarks = "", Long accountId = null) {
    return paymentService.addPaymentToTransaction(id, amount, mode, ref, remarks, accountId)
}
void deletePayment(Long txnId, Long paymentId) { paymentService.deletePayment(txnId, paymentId) }
Transaction clearAllPayments(Long id) { return paymentService.clearAllPayments(id) }
```

`createTransaction` and `updateTransaction` continue to call `advanceService.applyAdvanceToTransaction` and `paymentService.addPaymentRecord` (inject both services). Replace direct calls accordingly. The `advanceBalanceCalculator.adjustAdvanceBalance(...)` reversal call inside `updateTransaction` at line 208 should be routed through `advanceService.reverseAdvanceOnTransaction(...)`.

### A4. Acceptance

- `gradle build` compiles.
- No file outside the owner-files list is modified.
- Public signatures of facade methods on `TransactionService` are unchanged.
- All `@Transactional` boundaries preserved (no `REQUIRES_NEW`).

---

## Workstream B — Validation Centralization + WebController Repo Leak

**Owner files (exclusive write access):**
- `src/main/groovy/com/trading/app/controller/WebController.groovy` (modify)
- `src/main/groovy/com/trading/app/service/PartyService.groovy` (modify — add ONE method)
- `src/main/groovy/com/trading/app/util/InputValidator.groovy` (modify — add methods)

**MUST NOT TOUCH:** `TransactionService.groovy`, `PaymentService.groovy`, `AdvanceService.groovy`, or any other service.

### B1. Enrich `InputValidator.groovy`

Add these methods (preserve existing ones — do not delete `validateLocalDate`, `validateAmount`, `validateParty`, `validateTransaction`, `validateRequired`, `validateStringLength`, `validateIntRange`, `validateDecimalRange`, `validateQuantity`, `validateRate`):

```groovy
void validateId(Long id, String fieldName) {
    if (id == null || id <= 0) throw new RuntimeException("Invalid ${fieldName} ID")
}

void validateProduct(com.trading.app.entity.Product product) {
    if (!product) throw new RuntimeException("Product object cannot be null")
    validateRequired(product.name, "Product name")
    validateStringLength(product.name, "Product name", 255)
    validateRequired(product.unit, "Product unit")
}

void validateAccount(com.trading.app.entity.Account account) {
    if (!account) throw new RuntimeException("Account object cannot be null")
    validateRequired(account.name, "Account name")
    validateStringLength(account.name, "Account name", 255)
    if (!account.type) throw new RuntimeException("Account type must be specified")
    if (account.type == com.trading.app.entity.AccountType.BANK &&
        (!account.accountNumber || account.accountNumber.trim().isEmpty())) {
        throw new RuntimeException("Account Number is required for Bank accounts.")
    }
}

void validatePaymentMode(String mode) {
    if (!mode || mode.trim().isEmpty()) throw new RuntimeException("Payment mode cannot be empty")
}

void validatePaymentType(String type) {
    if (!type || type.trim().isEmpty()) throw new RuntimeException("Payment type cannot be empty")
    if (!['RECEIVED', 'PAID'].contains(type)) throw new RuntimeException("Payment type must be RECEIVED or PAID")
}
```

### B2. Add entity getter to `PartyService.groovy`

Add **one** new method (do not modify any other method):

```groovy
/**
 * Return the managed Party entity for use by controllers/services that need
 * the entity (not the DTO) — e.g. constructing a Transaction. Caller is
 * responsible for the surrounding transaction boundary.
 */
@Transactional(readOnly = true)
Party getEntityById(Long id) {
    return partyRepository.findById(id)
        .orElseThrow { new RuntimeException("Party not found: $id") }
}
```

### B3. WebController cleanup

For every block below, the duplicated inline validation goes away — `InputValidator` (or `TransactionValidator`) is the single source of truth at the service boundary. Entity annotations stay; they are the persistence guard.

**a) `createParty` (line ~89-106):** no change — already calls `inputValidator.validateParty`.

**b) `updateParty` (line ~115-135):** replace `if (!id || id <= 0) throw new RuntimeException("Invalid party ID")` with `inputValidator.validateId(id, "party")`.

**c) `createProduct` (line ~163-188):** replace the three inline checks (lines 167-175) with `inputValidator.validateProduct(product)`.

**d) `updateProduct` (line ~196-224):** replace `if (!id || id <= 0) ...` with `inputValidator.validateId(id, "product")`; replace lines 203-211 with `inputValidator.validateProduct(details)`.

**e) `deleteProduct` (line ~226-242):** replace `if (!id || id <= 0)` with `inputValidator.validateId(id, "product")`.

**f) `createTransaction` (line ~284-359):** 
- Replace inline checks (lines 298-303) with `inputValidator.validateId(partyId, "party")` + `inputValidator.validateId(productId, "product")`.
- **Line 305: REPLACE** `def partyEntity = partyRepository.findById(partyId).orElseThrow { ... }` with `def partyEntity = partyService.getEntityById(partyId)`.
- Leave the `transactionValidator.*` calls and `inputValidator.validateTransaction` as they are.

**g) `updateTransaction` (line ~379-431):** replace the three `if (... <= 0)` checks (lines 391-400) with three `inputValidator.validateId(...)` calls.

**h) `addPayment` (line ~450-488):** replace lines 461-466 with `inputValidator.validateId(id, "transaction")` + `inputValidator.validatePaymentMode(paymentMode)`.

**i) `deletePayment` (line ~490-511):** replace lines 495-500 with two `inputValidator.validateId(...)` calls.

**j) `clearAllPayments` (line ~513-529):** replace line 516-518 with `inputValidator.validateId(id, "transaction")`.

**k) `createCashPayment` (line ~557-639):**
- Replace lines 572-590 with: `inputValidator.validateId(partyId, "party")`, `inputValidator.validatePaymentType(type)`, `inputValidator.validateRequired(description, "Description")`, `inputValidator.validateId(accountId, "account")`.
- **Line 600: REPLACE** `def partyEntity = partyRepository.findById(partyId).orElseThrow { ... }` with `def partyEntity = partyService.getEntityById(partyId)`.

**l) `createAccount` (line ~848-875):** replace lines 852-864 with `inputValidator.validateAccount(account)`.

**m) `updateAccount` (line ~888-919):** replace lines 893-908 with `inputValidator.validateId(id, "account")` + `inputValidator.validateAccount(details)`.

**n) `createExpense` (line ~937-989):** replace lines 946-954 with `inputValidator.validateRequired(category, "Expense category")`, `inputValidator.validateRequired(description, "Description")`, `inputValidator.validateId(accountId, "account")`. Keep the existing `inputValidator.validateAmount`, `validateLocalDate`, `validateStringLength` calls.

**o) `deleteExpense` (line ~991-1007):** replace `if (!id || id <= 0)` with `inputValidator.validateId(id, "expense")`.

**p) `saveFirmSettings` (line ~1017-1046):** replace `if (!firmName || firmName.trim().isEmpty())` with `inputValidator.validateRequired(firmName, "Firm name")`.

**q) API endpoints (line ~755-828):** replace `if (!id || id <= 0)` patterns with `inputValidator.validateId(id, "...")`.

After all these edits, `partyRepository` in `WebController` is no longer used. **Delete the `@Autowired PartyRepository partyRepository` field at WebController:28 and the `com.trading.app.repository.*` star import is still needed for other repositories (none used directly), so remove that import too if unused.** Verify with a final grep.

### B4. Acceptance

- `gradle build` compiles.
- No file outside owner-files list is modified.
- `grep -n "partyRepository\." src/main/groovy/com/trading/app/controller/WebController.groovy` returns nothing.
- The inline duplicated checks listed in B3 are gone; `InputValidator`/`TransactionValidator` methods are now the only check sites.

---

## Coordination rules (READ ME)

1. The two workstreams touch DISJOINT files. They may run in parallel.
2. **Do not delete `validateAmount`, `validateParty`, `validateTransaction`, `validateLocalDate`, `validateRequired`, `validateStringLength`, `validateIntRange`, `validateDecimalRange`, `validateQuantity`, `validateRate`** from `InputValidator` — both workstreams depend on them.
3. **Do not modify entity files** (`entity/*.groovy`). Their annotations are the persistence guard layer and remain untouched.
4. Both workstreams must preserve back-compat for public service signatures used by `WebController`. `TransactionService` keeps facade methods for `addPaymentToTransaction`, `deletePayment`, `clearAllPayments`.
5. If you discover a conflict that isn't covered here, STOP and surface it — do not improvise.
