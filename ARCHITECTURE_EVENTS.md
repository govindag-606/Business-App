# Domain Events & Sagas Architecture

This document explains the event-driven architecture and saga patterns implemented to decouple services and ensure atomic multi-step workflows.

---

## Domain Events

Domain events represent important things that happened in the business. They decouple services: instead of `ServiceA` directly calling `ServiceB`, `ServiceA` publishes an event, and listeners act on it.

### Benefits
- **Loose Coupling:** Services don't know about each other; only about events they care about
- **Scalability:** Listeners can be async in the future (move to message queues)
- **Testability:** Mock listeners; test service in isolation
- **Auditability:** Event log shows what happened and when

### Events

#### TransactionCreatedEvent
Published when a transaction is created (PURCHASE or SALE).

**Listeners:**
- `BalanceUpdateListener.onTransactionCreated()` — Recalculates party balance
- `InventoryUpdateListener.onTransactionCreated()` — Updates inventory (add/remove stock)

**Flow:**
```
TransactionService.createTransaction(txn)
  → transactionRepository.save(txn)
  → eventPublisher.publishEvent(new TransactionCreatedEvent(txn, tenantId))
    → BalanceUpdateListener: recalculateBalance(party.id)
    → InventoryUpdateListener: removeStock(product.id, qty) OR addStock(...)
```

#### PaymentAppliedEvent
Published when a payment is applied to a transaction.

**Listeners:**
- `BalanceUpdateListener.onPaymentApplied()` — Recalculates party balance

**Flow:**
```
PaymentService.applyPayment(txn, amount)
  → paymentHistoryRepository.save(payment)
  → txn.dueAmount -= amount  // @Formula computes from DB
  → eventPublisher.publishEvent(new PaymentAppliedEvent(payment, txnId, partyId, amount, tenantId))
    → BalanceUpdateListener: recalculateBalance(party.id)
```

#### TransactionReversedEvent
Published when a transaction is reversed.

**Listeners:**
- `BalanceUpdateListener.onTransactionReversed()` — Recalculates party balance
- `InventoryUpdateListener.onTransactionReversed()` — Reverses inventory changes

**Flow:**
```
TransactionReversalSaga.reverseTransaction(txnId)
  → paymentService.clearAllPayments(txnId)
  → txn.status = REVERSED
  → transactionRepository.save(txn)
  → eventPublisher.publishEvent(new TransactionReversedEvent(txn, tenantId))
    → BalanceUpdateListener: recalculateBalance(party.id)
    → InventoryUpdateListener: reverseStock changes
```

---

## How to Add a New Event Listener

If you want to add a side effect to an existing event (e.g., send email on transaction creation):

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

### Unit Test: Service publishes event, no listener
```groovy
@SpringBootTest
class TransactionServiceEventTest {
    @Autowired TransactionService transactionService
    @Autowired ApplicationEventPublisher eventPublisher
    @MockBean BalanceUpdateListener balanceListener
    
    @Test
    void testTransactionPublishesEvent() {
        def txn = new Transaction(...)
        transactionService.createTransaction(txn)
        
        // Verify event was published (can check via spy/mock if needed)
        verify(eventPublisher, times(1)).publishEvent(any(TransactionCreatedEvent))
    }
}
```

### Integration Test: Event + Listener
```groovy
@SpringBootTest
class BalanceUpdateListenerTest {
    @Autowired ApplicationEventPublisher eventPublisher
    @Autowired PartyBalanceService balanceService
    
    @Test
    void testBalanceUpdatedOnTransactionEvent() {
        def txn = new Transaction(party: party, amount: 100)
        def event = new TransactionCreatedEvent(this, txn, 1L)
        
        eventPublisher.publishEvent(event)
        
        def updatedParty = partyRepository.findById(party.id).get()
        assertEquals(100, updatedParty.currentBalance)
    }
}
```

---

## Error Handling in Events & Sagas

### Event Listener Errors
If a listener throws an exception, the saga continues (event listeners are independent).

```groovy
// If BalanceUpdateListener throws, InventoryUpdateListener still runs
```

**Best Practice:** Wrap listener logic in try-catch; log errors; don't propagate to caller.

### Saga Errors
If a saga step fails, rollback via compensating transaction:

```groovy
@EventListener
void onTransactionCreated(TransactionCreatedEvent event) {
    try {
        // Do work
    } catch (Exception e) {
        // Compensate: undo step 2
        log.error("Listener failed: {}", e)
        // Optionally publish a failure event
    }
}
```

---

## Future: Async Events

Currently, events are synchronous (listeners run before method returns). For high-traffic scenarios, make listeners async:

```groovy
@Component
@EnableAsync
class BalanceUpdateListener {
    
    @EventListener
    @Async("taskExecutor")
    void onTransactionCreated(TransactionCreatedEvent event) {
        // Runs in thread pool; doesn't block caller
        partyBalanceService.recalculateBalance(event.transaction.party.id)
    }
}
```

Benefits:
- Faster transaction creation (don't wait for balance recalc)
- Scales to high volume
- Trade-off: eventual consistency (balance updates after small delay)

---

## Summary

- **Events:** Decouple services; publish-subscribe pattern
- **Sagas:** Orchestrate multi-step workflows; ensure atomicity
- **Testing:** Unit test publishers; integration test listeners
- **Future:** Move to async event listeners (message queues) if needed

For questions or adding new events, see existing listeners in `src/main/groovy/com/trading/app/event/listener/`.
