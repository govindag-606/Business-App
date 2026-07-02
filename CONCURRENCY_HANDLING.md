# Concurrency Handling: Multi-User Safety

This document explains how the Trading App ensures data consistency when multiple users work simultaneously.

---

## Core Principle: ACID Transactions

**Accounting systems require ACID compliance** (Atomic, Consistent, Isolated, Durable), not eventual consistency.

**Our approach:** All critical operations happen within `@Transactional` boundaries.

```groovy
@Transactional  // All-or-nothing
void createTransaction(txn) {
    save(txn)              // Step 1
    updateInventory(txn)   // Step 2
    updateBalance(txn)     // Step 3
    initPayment(txn)       // Step 4
    // If we reach here: ALL 4 committed ✅
    // If ANY fails: ALL 4 rolled back ✅
}
```

---

## How It Works: Two Users, Same Firm

```
Raj (User ID = 10) and Priya (User ID = 10) work on same firm simultaneously.

Raj creates transaction:
  09:00:01 - @Transactional begins
  09:00:02 - Lock Party row (PESSIMISTIC_WRITE)
  09:00:03 - Save transaction ✅
  09:00:04 - Update inventory ✅
  09:00:05 - Update balance ✅
  09:00:06 - Commit ✅ (lock released)

Priya creates transaction (same party):
  09:00:02 - @Transactional begins
  09:00:02 - Try to lock Party row... ⏳ WAITS (Raj has lock)
  09:00:07 - Raj's commit finished; lock released
  09:00:07 - Priya's lock acquired ✅
  09:00:08 - Save transaction ✅
  09:00:09 - Update inventory ✅ (with fresh data from DB)
  09:00:10 - Update balance ✅ (with fresh data from DB)
  09:00:11 - Commit ✅

RESULT: Both transactions succeeded, data consistent ✓
```

---

## Pessimistic Locks

**Lock = "I'm modifying this; no one else can touch it until I'm done."**

### Where We Lock

```groovy
// 1. Party balance updates
def party = partyRepository.findByIdForUpdate(id)  // LOCK until commit
party.currentBalance -= amount
partyRepository.save(party)

// 2. Transaction status changes
def txn = transactionRepository.findByIdWithPaymentsForUpdate(id)  // LOCK
txn.status = REVERSED
transactionRepository.save(txn)

// 3. Inventory updates
def inventory = inventoryRepository.findByIdForUpdate(id)  // LOCK
inventory.quantity -= qty
inventoryRepository.save(inventory)
```

### How Locks Work

```
Database:
┌─────────────────────────┐
│ Party (id=5)            │
│ balance = 10000         │
│ [LOCKED by txn#123]     │
└─────────────────────────┘

Raj's transaction #123:
  ├─→ SELECT * FROM party WHERE id=5 FOR UPDATE
  │   └─→ ✅ Lock acquired; no one else can read/write this row
  ├─→ UPDATE party SET balance = 8000
  │   └─→ ✅ Only Raj can modify it
  └─→ COMMIT
      └─→ ✅ Lock released

Priya's transaction #124:
  ├─→ SELECT * FROM party WHERE id=5 FOR UPDATE
  │   └─→ ⏳ WAITS: Row is locked by txn#123
  ├─→ [Raj commits]
  ├─→ ✅ Lock released; Priya's query proceeds
  └─→ Reads fresh data from DB (balance = 8000)
```

---

## Rollback Behavior

### If All Succeeds

```groovy
@Transactional
void createTransaction(txn) {
    transactionRepository.save(txn)  // Insert succeeds ✅
    inventoryService.update(...)     // Update succeeds ✅
    partyBalanceService.update(...)  // Update succeeds ✅
    // Reach end of method
}
// Spring commits all changes ✅
```

### If Any Step Fails

```groovy
@Transactional
void createTransaction(txn) {
    transactionRepository.save(txn)  // Insert succeeds ✅
    inventoryService.update(...)     // Throws exception ❌
    partyBalanceService.update(...)  // Never runs
    // Exception propagates
}
// Spring rolls back ALL changes ✅
// txn removed from DB (as if it never happened)
```

### Result: No Partial States

```
Scenario: Priya's transaction fails

Before:
  Transaction: doesn't exist
  Inventory: 100 units
  Balance: 5000

Priya's request:
  Step 1: Save transaction ✅
  Step 2: Update inventory... DB timeout ❌

After (rollback):
  Transaction: doesn't exist (rolled back)
  Inventory: 100 units (rolled back)
  Balance: 5000 (unchanged)

User sees: "Error: Transaction failed. Please try again."
Data is clean; nothing partial.
```

---

## Isolation Levels

Spring uses database default (typically READ_COMMITTED):

```groovy
@Transactional(isolation = Isolation.READ_COMMITTED)
void createTransaction(...) { ... }
```

**What this means:**
- Raj's uncommitted changes are invisible to Priya
- Priya can't see balance until Raj commits
- Prevents "dirty reads" (reading incomplete updates)

---

## Lock Timeout

If a lock is held too long (> 30 seconds):

```
Database timeout exception:
  "Lock timeout exceeded: Unable to acquire lock for 30000ms"

User sees: "Error: Database is busy. Please try again."

What happens:
  @Transactional catches exception
  Rolls back all changes
  User retries (usually succeeds)
```

**This is SAFE:** Timeout means cleanup; partial state prevented.

---

## Common Scenarios

### Scenario 1: Two Payments to Same Transaction

```
Transaction: Invoice #101 (due: ₹10,000)

Raj applies: ₹6,000
Priya applies: ₹3,000
Both simultaneously

Payment service:
@Transactional
void applyPayment(txn, amount) {
    txn = transactionRepository.findByIdWithPaymentsForUpdate(txn.id)  // LOCK
    
    def payment = new PaymentHistory(amount: amount)
    paymentHistoryRepository.save(payment)
    
    txn.dueAmount = recalculate()  // @Formula: always fresh
}

Timeline:
  Raj: Lock txn, saves ₹6000 payment, updates dueAmount = 4000, releases lock ✅
  Priya: Waits for lock
  Raj: Commits
  Priya: Acquires lock, reads fresh dueAmount = 4000, saves ₹3000 payment, dueAmount = 1000 ✅

Result: Both payments recorded; dueAmount is correct ✓
```

### Scenario 2: Reverse While Paying

```
User A: Reverses transaction #101
User B: Applies payment to txn #101

What happens:
  A: Lock txn, sets status=REVERSED, commits ✅
  B: Waits for lock
  A: Commits
  B: Acquires lock, reads status=REVERSED
     PaymentService.applyPayment() checks:
       if (txn.status != ACTIVE) throw InvalidTransactionException
     ❌ Error: "Can't pay a REVERSED transaction"

Result: B's payment is rejected (data protected) ✓
```

### Scenario 3: High Concurrency (10 users, same party)

```
10 users from same firm, all creating transactions to same party, all at 09:00:01

What happens:
  User 1: Locks party, updates, commits (0.5 seconds)
  User 2: Waits for lock (0.5 seconds)
  User 3: Waits for lock (1.0 seconds)
  User 4: Waits for lock (1.5 seconds)
  ...
  User 10: Waits for lock (4.5 seconds)

All succeed, but User 10 takes 5 seconds.
System is SAFE, just SLOW under high concurrency.

If this becomes a problem: Consider async listeners + message queue.
But for now (1-100 users): This is fine.
```

---

## What Can Break (Rare Cases)

### Deadlock

```
Raj: Locks party A, then tries to lock party B
Priya: Locks party B, then tries to lock party A

Result: DEADLOCK (both waiting forever for the other)

Mitigation:
  1. Always lock in same order (Party first, then Transaction)
  2. Database timeout kills deadlock after 30s
  3. Spring rolls back; user retries
```

**Current status:** Low risk (we lock consistently).

### Slow Queries

```
Raj's lock held for 10 seconds (slow disk I/O)
Priya waits 10 seconds (user sees frozen screen)

Mitigation:
  1. Database indexes on frequently locked columns
  2. Keep transactions short
  3. Monitor slow queries
```

**Current status:** OK for 1-100 users.

---

## Testing Concurrency

### Test 1: Two Users Modify Same Party

```groovy
@SpringBootTest
class ConcurrencyTest {
    
    @Test
    void testTwoUsersModifyPartyBalance() {
        def party = partyRepository.save(new Party(name: "XYZ", balance: 0))
        
        def t1 = Thread.start {
            TenantContext.setUserId(10L)  // Raj
            transactionService.createTransaction(
                new Transaction(party: party, amount: 2000))
        }
        
        def t2 = Thread.start {
            TenantContext.setUserId(10L)  // Priya (same firm)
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

### Test 2: Rollback on Failure

```groovy
@Test
void testTransactionRollsBackOnFailure() {
    // Mock inventory to fail
    doThrow(new RuntimeException("Inventory error"))
        .when(inventoryService).removeStock(anyLong(), any())
    
    // Try to create transaction
    assertThrows(RuntimeException.class) {
        transactionService.createTransaction(txn)
    }
    
    // Verify: txn NOT in DB (rolled back)
    def notFound = transactionRepository.findById(txn.id)
    assertTrue(notFound.isEmpty())  ✓
    
    // Verify: balance NOT changed
    def party = partyRepository.findById(txn.party.id).get()
    assertEquals(0, party.currentBalance)  ✓
}
```

---

## Summary

| Aspect | Approach | Result |
|--------|----------|--------|
| **Critical ops atomicity** | All within `@Transactional` | All-or-nothing ✅ |
| **Race conditions** | Pessimistic locks | Serialized updates ✅ |
| **Isolation** | @TenantId filtering | Tenant data separate ✅ |
| **Partial states** | Rollback on any failure | No inconsistency ✅ |
| **Concurrency** | Lock-wait serialization | Safe, not super-fast ✅ |

---

## When to Upgrade

**Current setup works for:** 1-100 concurrent users

**Upgrade needed if:**
- Lock contention becomes bottleneck (timeouts > 30s)
- Users complain "system is slow"
- Monitor shows avg response time > 5s

**Next step:** Move listeners to async queue (Kafka/RabbitMQ), remove locks from listeners.
