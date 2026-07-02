# Domain Events & Sagas Architecture

This document explains the event-driven architecture and saga patterns implemented for auditing and logging.

---

## Domain Events (Audit/Logging Only)

Domain events represent important business actions for logging purposes.

### Important Note: Events Are NOT For Critical Operations

**Events run AFTER transaction commits** — they are for logging/auditing, NOT for business-critical operations.

**Critical operations** (inventory updates, balance calculations) happen WITHIN `@Transactional` boundaries in the service layer.

### Benefits
- **Auditability:** Event log shows what happened and when
- **Future Extensibility:** Easy to add new listeners later (email, webhooks, etc.)
- **Loose Coupling:** Services don't need to know about audit logging

### Important Limitation
- Events run AFTER transaction commits
- If a listener fails, transaction is already committed
- Listeners should handle their own errors gracefully
- Listeners are NOT critical to system correctness

### Events

#### TransactionCreatedEvent
Published when a transaction is created (PURCHASE or SALE).

**Listeners:**
- `BalanceUpdateListener.onTransactionCreated()` — Logs transaction creation
- `InventoryUpdateListener.onTransactionCreated()` — Logs inventory change

**Flow:**
```
TransactionService.createTransaction(txn)
  ├─→ Within @Transactional:
  │    ├─→ transactionRepository.save(txn) ✅
  │    ├─→ inventoryService.removeStock() OR addStock() ✅ (within transaction)
  │    └─→ partyBalanceService.recalculate() ✅ (within transaction)
  │
  └─→ AFTER transaction commits:
       ├─→ eventPublisher.publishEvent(new TransactionCreatedEvent(txn))
       │   ├─→ BalanceUpdateListener: Logs what happened
       │   └─→ InventoryUpdateListener: Logs what happened
```

**Key Point:** Balance and inventory are updated IN the transaction (guaranteed).
Listeners just log it AFTER (audit trail).


#### PaymentAppliedEvent
Published when a payment is applied to a transaction.

**Listeners:**
- `BalanceUpdateListener.onPaymentApplied()` — Logs payment application

**Flow:**
```
PaymentService.applyPayment(txn, amount)
  ├─→ Within @Transactional:
  │    ├─→ paymentHistoryRepository.save(payment) ✅
  │    ├─→ txn.dueAmount -= amount (@Formula recalculates from DB) ✅
  │    └─→ partyBalanceService.recalculate() ✅ (within transaction)
  │
  └─→ AFTER transaction commits:
       └─→ BalanceUpdateListener: Logs payment applied
```

**Key Point:** Balance is updated IN the transaction (guaranteed atomic).
Listener just logs it AFTER.


#### TransactionReversedEvent
Published when a transaction is reversed.

**Listeners:**
- `BalanceUpdateListener.onTransactionReversed()` — Logs transaction reversal
- `InventoryUpdateListener.onTransactionReversed()` — Logs inventory reversal

**Flow:**
```
TransactionReversalSaga.reverseTransaction(txnId)
  ├─→ Within @Transactional:
  │    ├─→ paymentService.clearAllPayments(txnId) ✅
  │    ├─→ txn.status = REVERSED ✅
  │    ├─→ transactionRepository.save(txn) ✅
  │    ├─→ inventoryService.reverseStock() ✅ (within transaction)
  │    └─→ partyBalanceService.recalculate() ✅ (within transaction)
  │
  └─→ AFTER transaction commits:
       ├─→ BalanceUpdateListener: Logs transaction reversal
       └─→ InventoryUpdateListener: Logs inventory reversal
```

**Key Point:** All updates are within one @Transactional block (atomic).
If ANY step fails, entire reversal rolls back. Listeners only log AFTER success.


---

## How to Add a New Event Listener

Listeners are for **non-critical side effects** (email, notifications, logging, analytics).

**IMPORTANT:** Do NOT add critical business logic to listeners. All critical operations
(balance, inventory, status) must happen WITHIN `@Transactional` in the service layer.

If you want to add a non-critical side effect to an existing event (e.g., send email on transaction creation):

### Step 1: Create a Listener Component

```groovy
// src/main/groovy/com/trading/app/event/listener/EmailNotificationListener.groovy
@Component
class EmailNotificationListener {

    @Autowired EmailService emailService
    
    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            emailService.notifyPartyOfTransaction(txn.party.email, txn)
        } finally {
            TenantContext.clear()
        }
    }
}
```

### Step 2: Spring Auto-Detects
No additional configuration needed. Spring's `@EventListener` finds your listener and wires it.

### Step 3: Test
```groovy
@SpringBootTest
class EmailNotificationListenerTest {
    @Autowired ApplicationEventPublisher eventPublisher
    @Autowired EmailService emailService
    
    @Test
    void testEmailSentOnTransactionCreated() {
        def txn = new Transaction(...)
        eventPublisher.publishEvent(new TransactionCreatedEvent(this, txn, 1L))
        
        verify(emailService).notifyPartyOfTransaction(...)
    }
}
```

---

## Sagas

A saga is a long-running transaction that coordinates multiple services. It ensures atomicity: all steps succeed, or the saga rolls back via compensating transactions.

### When to Use a Saga
- Multi-step workflows (3+ operations across services)
- Operations that must all succeed or all fail
- Complex business workflows (refunds, reversals, settlements)

### Saga Pattern: Orchestration vs Choreography

**Orchestration (used here):**
- Central saga coordinator (e.g., `AdvanceRefundSaga`) calls services in order
- Simpler to understand; easier to test
- Single-database (no distributed transactions)

**Choreography:**
- Services listen to events and act
- More decoupled; scales to microservices
- Harder to debug; eventual consistency trade-offs

---

## Implemented Sagas

### 1. AdvanceRefundSaga

**Purpose:** Refund advance received from a party (BUYER advance).

**Steps:**
1. Validate refund amount (0 < amount <= advanceReceived)
2. Create refund record (durable point)
3. Update party.advanceReceived
4. Recalculate party balance

**Usage:**
```groovy
@Autowired AdvanceRefundSaga advanceRefundSaga

void handleRefundRequest(Long partyId, BigDecimal amount) {
    advanceRefundSaga.refundAdvance(partyId, amount, "Refund for overpayment")
}
```

**Atomicity:** All-or-nothing. If step 3 fails, step 2 is marked as failed (compensating transaction).

---

### 2. TransactionReversalSaga

**Purpose:** Reverse a transaction (undo PURCHASE or SALE).

**Steps:**
1. Validate transaction is ACTIVE
2. Clear all payments (soft-delete)
3. Mark transaction as REVERSED
4. Restore dueAmount to original amount
5. Recalculate party balance
6. [Event] Trigger inventory reversal

**Usage:**
```groovy
@Autowired TransactionReversalSaga reversalSaga

void handleReverseRequest(Long transactionId) {
    reversalSaga.reverseTransaction(transactionId)
}
```

**Atomicity:** All-or-nothing. If any step fails, transaction remains ACTIVE (no partial reversal).

---

## How to Create a New Saga

Follow the `AdvanceRefundSaga` pattern:

```groovy
@Component
class MyComplexWorkflowSaga {
    @Autowired ServiceA serviceA
    @Autowired ServiceB serviceB
    
    @Transactional
    void execute(Input input) {
        try {
            // Step 1: Validate input
            if (input.invalid) throw ValidationException
            
            // Step 2: Perform durable action (point of no return)
            def record = serviceA.create(input)  // Saved to DB
            
            // Step 3+: Perform dependent operations
            serviceB.update(record)
            
            log.info("Workflow completed: recordId={}", record.id)
        } catch (Exception e) {
            // Compensating transaction (optional)
            serviceA.markAsFailed(input)
            log.error("Workflow failed: {}", e.message)
            throw e
        }
    }
}
```

---

## Service Dependencies (Before & After)

### BEFORE (Tightly Coupled)
```
TransactionService
  ├─→ PartyService (direct call)
  ├─→ ProductService (direct call)
  ├─→ InventoryService (direct call)
  └─→ PaymentService (direct call)
```
**Problem:** TransactionService has 4 direct dependencies; hard to test.

### AFTER (Event-Driven)
```
TransactionService
  └─→ publishes TransactionCreatedEvent

  Listeners (independent):
    ├─→ BalanceUpdateListener → PartyBalanceService
    └─→ InventoryUpdateListener → InventoryService

PaymentService
  └─→ publishes PaymentAppliedEvent

  Listeners (independent):
    └─→ BalanceUpdateListener → PartyBalanceService
```
**Benefit:** TransactionService is decoupled; listeners act independently.

---

## Testing Domain Events

### Unit Test: Verify Critical Operations Happen in Transaction
```groovy
@SpringBootTest
class TransactionServiceAtomicityTest {
    @Autowired TransactionService transactionService
    @Autowired TransactionRepository transactionRepository
    @Autowired InventoryRepository inventoryRepository
    
    @Test
    void testTransactionCreationIsAtomic() {
        def party = partyRepository.save(new Party(...))
        def product = productRepository.save(new Product(...))
        
        transactionService.createTransaction(
            new Transaction(party: party, product: product, amount: 100))
        
        // Verify: ALL updates succeeded atomically
        def txn = transactionRepository.findById(txn.id).get()
        assertEquals(100, txn.amount)  ✓
        
        def inventory = inventoryRepository.findById(product.id).get()
        assertEquals(-5, inventory.quantity)  // Stock deducted ✓
        
        def updatedParty = partyRepository.findById(party.id).get()
        assertEquals(-100, updatedParty.currentBalance)  // Balance updated ✓
    }
    
    @Test
    void testTransactionRollsBackOnFailure() {
        // Mock InventoryService to throw exception
        doThrow(new RuntimeException("Inventory error"))
            .when(inventoryService).updateStock(anyLong(), any())
        
        // Try to create transaction
        assertThrows(RuntimeException.class) {
            transactionService.createTransaction(txn)
        }
        
        // Verify: Transaction ROLLED BACK (not in DB)
        def notFound = transactionRepository.findById(txn.id)
        assertTrue(notFound.isEmpty())  ✓
        
        // Verify: Balance NOT updated
        def party = partyRepository.findById(txn.party.id).get()
        assertEquals(0, party.currentBalance)  // Unchanged ✓
    }
}
```

### Note: Listener Tests

Listeners are for logging/auditing. If they fail, system correctness is unaffected:

```groovy
@Test
void testListenerFailureDoesntAffectTransaction() {
    // Mock listener to throw exception
    doThrow(new RuntimeException("Email service down"))
        .when(emailListener).onTransactionCreated(any())
    
    // Create transaction (listener is mocked to fail)
    transactionService.createTransaction(txn)
    
    // Verify: Transaction STILL succeeded (listener failure doesn't matter)
    def saved = transactionRepository.findById(txn.id).get()
    assertNotNull(saved)  ✓
}
```

---

## Error Handling in Sagas

### Saga Errors: All-or-Nothing Rollback

If ANY step in a saga fails, ALL changes rollback. Example:

```groovy
@Component
class TransactionReversalSaga {
    @Transactional  // All steps in one transaction
    void reverseTransaction(txnId) {
        try {
            paymentService.clearPayments(txnId)       // Step 1
            txn.status = REVERSED                      // Step 2
            transactionRepository.save(txn)            // Step 3
            inventoryService.reverseStock(...)         // Step 4
            partyBalanceService.recalculate(...)       // Step 5
            // All 5 steps succeeded; transaction commits
        } catch (Exception e) {
            // ANY step failed; Spring rolls back ALL steps
            log.error("Reversal failed, rolling back: {}", e)
            throw e  // Transaction rolls back
        }
    }
}
```

**Result:** Transaction is either fully reversed or fully unchanged. No partial state.

### Listener Errors: Graceful Degradation

Listeners are non-critical. They should handle their own errors:

```groovy
@EventListener
void onTransactionCreated(TransactionCreatedEvent event) {
    try {
        emailService.notifyParty(event.transaction.party.email)
    } catch (Exception e) {
        log.warn("Email notification failed: {}", e.message)
        // Don't rethrow; don't crash listener
        // Transaction already committed; email is just a bonus
    }
}
```

**Result:** Even if email fails, transaction is committed. User still got the transaction.

---

## Summary

- **Events:** For logging/auditing ONLY (non-critical side effects)
- **Sagas:** Orchestrate multi-step workflows with atomic @Transactional boundaries
- **Critical Operations:** Happen IN service layer within @Transactional, NOT in listeners
- **Atomicity:** If ANY step fails, entire @Transactional rolls back
- **Testing:** Test that ALL critical ops succeed atomically; test rollback on failure

## Key Principle

```
CRITICAL (must succeed or rollback):
  ├─→ Balance updates
  ├─→ Inventory updates
  ├─→ Status changes
  └─→ Happens IN @Transactional service methods

NON-CRITICAL (can fail without affecting transaction):
  ├─→ Email notifications
  ├─→ Logging/auditing
  ├─→ Webhooks
  └─→ Happens IN event listeners (AFTER transaction commits)
```

For questions or adding new events, see existing listeners in `src/main/groovy/com/trading/app/event/listener/`.
