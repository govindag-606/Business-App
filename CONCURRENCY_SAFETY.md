# Concurrency Safety: Multi-User Handling

This document explains how the Trading App handles multiple users from the same firm working simultaneously, and what's protected vs. what could break.

---

## Overview

**Scenario:** Raj and Priya are accountants at Firm ABC. Both working at 09:00:01.

**Challenges:**
1. Race conditions on shared data (party balance, inventory stock)
2. Event listener failures (inventory update fails, but transaction already saved)
3. Concurrent modifications to same entities

**Solution:** Pessimistic locking + error handling (dead letter queue)

---

## What's Protected ✅

### 1. Party Balance (Pessimistic Lock)
```groovy
def createTransaction(txn) {
    def party = partyRepository.findByIdForUpdate(txn.partyId)  // LOCK
    party.currentBalance -= txn.amount
    partyRepository.save(party)
}
```

**Timeline:**
```
09:00:01 - Raj reads party.balance (LOCKED by Raj)
09:00:02 - Priya tries to read... WAITS (Raj has lock)
09:00:03 - Raj updates balance, releases lock
09:00:04 - Priya reads balance (fresh from DB), updates, releases lock
```

**Status:** ✅ **SAFE** - Serialized; no lost updates.

---

### 2. Transaction Status (Pessimistic Lock)
```groovy
def reverseTransaction(txnId) {
    def txn = transactionRepository.findByIdWithPaymentsForUpdate(txnId)  // LOCK
    txn.status = REVERSED
}
```

**Problem prevented:** Reversing same transaction twice simultaneously.

**Status:** ✅ **SAFE** - Only one thread can reverse; second gets "can't reverse REVERSED" error.

---

### 3. Payment History via @Formula
```groovy
class Transaction {
    @Formula("SELECT SUM(ph.amount) FROM payment_history ph WHERE ph.transaction_id = id")
    BigDecimal paidAmount
}
```

**Problem prevented:** Two payments applied simultaneously showing stale dueAmount.

**Status:** ✅ **SAFE** - @Formula always recalculates from DB; never cached.

---

### 4. Inventory Stock (Pessimistic Lock) — NOW FIXED ✅
```groovy
// InventoryUpdateListener (event listener)
def updateInventory(productId, quantity, ...) {
    def inventory = inventoryRepository.findByIdForUpdate(productId)  // LOCK (NEW)
    inventory.quantity -= quantity
    inventoryRepository.save(inventory)
}
```

**Status:** ✅ **SAFE** - Added pessimistic lock; no more race condition.

---

### 5. Advance Balance Consumption
**Status:** ✅ **SAFE** - Uses same pessimistic lock as party (caller locks first).

---

## What's Protected with Error Handling 🟡

### 1. Event Listener Failures (Dead Letter Queue)

**Scenario:**
```
Transaction saved ✅
BalanceUpdateListener runs ✅
InventoryUpdateListener FAILS ❌ (DB timeout)
```

**OLD:** Failed listener silently ignored; inventory not updated.

**NEW:** Failed listener queued to dead letter table; admin can retry.

```groovy
// InventoryUpdateListener
@EventListener
void onTransactionCreated(event) {
    try {
        updateInventory(...)
    } catch (Exception e) {
        deadLetterService.queue(event, "InventoryUpdateListener", e)
        // Don't rethrow; don't block transaction
    }
}
```

**Dead Letter Queue:**
- Table: `dead_letter`
- Columns: eventType, listenerName, errorMessage, status (PENDING, RETRIED, RESOLVED)
- Admin UI: `/admin/dead-letters` — view failed listeners, retry manually

**Status:** 🟡 **EVENTUAL CONSISTENCY** - Transaction succeeds; listener retry later.

---

## What Could Still Break (Rare Edge Cases) 🔴

### Edge Case 1: Listener Failure + Admin Action

```
Scenario:
09:00:01 - Transaction created, saved ✅
09:00:02 - InventoryUpdateListener fails ❌ (queued to dead letter)
09:00:03 - Admin manually adjusts inventory (thinking it wasn't updated)
09:00:04 - Listener retried, inventory updated AGAIN
          → Inventory now over-adjusted

Result: Inventory = quantity + transaction + manual adjustment (WRONG)
```

**Mitigation:** Admin should check dead letter queue BEFORE manually adjusting.

**UI:** Dead letter dashboard shows failed listeners.

---

### Edge Case 2: High Concurrency + Lock Contention

```
100 users from same firm, all creating transactions simultaneously
All lock party row
Queries queue up, wait for locks
System becomes slow (lock waits exceed 30s)
Database timeout; transaction fails with: "Lock timeout exceeded"

Result: User sees error; transaction must be retried
```

**Mitigation:**
- Lock timeout is OK (safe failure; user retries)
- For 100+ concurrent users, consider async queue-based listeners (future)

**Status:** Acceptable (fails safely; not corrupted)

---

### Edge Case 3: Listener Retry Twice Simultaneously

```
Admin clicks "Retry" on dead letter #123
Retry job starts processing
Admin clicks "Retry" again (accidentally)
Both processes invoke listener with same event

Result: Inventory updated twice (WRONG)
```

**Mitigation:** Dead letter status = PENDING → RETRYING → RESOLVED (prevents double-retry).

**Status:** Low risk (UI prevents double-click with button disable).

---

## Dead Letter Queue: How It Works

### When a Listener Fails
```groovy
try {
    inventoryService.addStock(productId, qty)
} catch (Exception e) {
    deadLetterService.queue(event, "InventoryUpdateListener", e)
    // Don't rethrow; listener failure ≠ transaction failure
}
```

**Saved to DB:**
- `eventType` = "TransactionCreatedEvent"
- `listenerName` = "InventoryUpdateListener"
- `errorMessage` = "Connection timeout"
- `status` = "PENDING"
- `retryCount` = 0

### Admin Views Dead Letters
```
URL: /admin/dead-letters

Shows:
✓ Event type (TransactionCreatedEvent)
✓ Listener (InventoryUpdateListener)
✓ Error (Connection timeout)
✓ Failure time (2026-07-02 14:05:23)
✓ Actions: [Retry] [Resolve]
```

### Admin Retries
```
Click [Retry]
→ deadLetterService.retryDeadLetter(id)
→ status = "RETRIED"
→ retryCount = 1
→ Listener is manually invoked (or job worker re-processes)
→ If succeeds: status = "RESOLVED"
→ If fails: status remains "PENDING" for next retry
```

---

## Concurrency Rules

### DO ✅
1. **Lock before read-modify-write:** `findByIdForUpdate()` always
2. **Catch listener exceptions:** Never let listener failure block transaction
3. **Queue failures:** Use dead letter service
4. **Check status before action:** `if (txn.status == ACTIVE) { ... }`
5. **Use @Formula for computed fields:** Always fresh from DB

### DON'T ❌
1. **Direct service calls from listeners:** Use events
2. **Assume in-memory caches are fresh:** Always query DB
3. **Share mutable objects between threads:** Each request = new object
4. **Ignore listener errors:** Queue to dead letter
5. **Update inventory without lock:** Always lock before quantity change

---

## Testing Multi-User Scenarios

### Unit Test: Verify Lock Works
```groovy
@SpringBootTest
class ConcurrencyTest {
    
    @Test
    void testTwoUsersModifyPartyBalance() {
        def party = partyRepository.save(new Party(name: "XYZ", balance: 0))
        
        def t1 = Thread.start {
            TenantContext.setUserId(10L)
            transactionService.createTransaction(
                new Transaction(party: party, amount: 2000))
        }
        
        def t2 = Thread.start {
            TenantContext.setUserId(10L)
            transactionService.createTransaction(
                new Transaction(party: party, amount: 1000))
        }
        
        t1.join()
        t2.join()
        
        def result = partyRepository.findById(party.id).get()
        assertEquals(-3000, result.currentBalance)  // Both applied ✓
    }
}
```

### Integration Test: Verify Dead Letter Queue
```groovy
@Test
void testFailedListenerQueued() {
    // Mock InventoryService to throw error
    doThrow(new RuntimeException("DB error"))
        .when(inventoryService).addStock(anyLong(), any())
    
    // Create transaction
    transactionService.createTransaction(txn)
    
    // Verify transaction saved
    def saved = transactionRepository.findById(txn.id).get()
    assertNotNull(saved)  ✓
    
    // Verify listener failure queued
    def deadLetters = deadLetterRepository.findPendingByTenant(1L)
    assertEquals(1, deadLetters.size())
    assertEquals("InventoryUpdateListener", deadLetters[0].listenerName)
}
```

---

## Summary Table

| Scenario | Protection | Status | Action |
|----------|-----------|--------|--------|
| Two users modify party balance | Pessimistic lock | ✅ Safe | None |
| Two users apply payments | @Formula recalc | ✅ Safe | None |
| One reverses, one pays | Status check | ✅ Safe | None |
| Inventory updates (concurrent) | Pessimistic lock (NEW) | ✅ Safe | None |
| Listener fails | Dead letter queue (NEW) | 🟡 Eventually consistent | Admin retries |
| High lock contention (100+ users) | Timeout graceful fail | 🟡 Acceptable | User retries |

---

## Migration Path: When to Upgrade

### Now (1-100 users): Current setup
- Pessimistic locks sufficient
- Dead letter queue captures failures
- Manual retry OK

### Future (100-1000 users): Async listeners
```groovy
@Component
@EnableAsync
class BalanceUpdateListener {
    @EventListener
    @Async("taskExecutor")
    void onTransactionCreated(event) {
        // Runs in thread pool; doesn't block transaction
        partyBalanceService.recalculateBalance(event.transaction.party.id)
    }
}
```

Benefits:
- Non-blocking (fast transaction response)
- Natural retry via job queue
- Scales to high concurrency

Trade-off:
- Eventual consistency (balance updates after delay)
- Requires message queue (Kafka, RabbitMQ)

---

## FAQ

**Q: Why not use optimistic locking for inventory?**  
A: High contention (many concurrent updates). Optimistic locks cause "conflict" exceptions; pessimistic is cleaner.

**Q: What if dead letter retry also fails?**  
A: Status stays PENDING; admin can view, diagnose, retry again. Eventually manual intervention needed.

**Q: Can a listener lock deadlock with transaction?**  
A: Only if listener tries to lock party and transaction simultaneously. Current listeners don't (they receive already-saved entities). If future listeners lock, must use same order as TransactionService.

**Q: Why @Formula and not cached balance?**  
A: Cached balance can go stale. @Formula recalculates on every read; guaranteed fresh.

**Q: What happens if DB lock timeout?**  
A: Exception thrown; transaction rolled back; user sees error "Lock timeout, please retry." Safe failure.

---

## Monitoring

### What to Watch
```sql
-- Dead letters accumulating?
SELECT COUNT(*) FROM dead_letter WHERE status = 'PENDING';

-- Which listeners failing?
SELECT listener_name, COUNT(*) FROM dead_letter 
WHERE status = 'PENDING' GROUP BY listener_name;

-- Lock contention?
-- (Database-specific; check slow query log)
```

### Alert Thresholds
- Pending dead letters > 10: Investigate
- Same listener failing repeatedly: Alert on-call
- Lock wait time > 5s: Slow query (performance issue)

