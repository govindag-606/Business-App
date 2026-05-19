# Advance Payment Fix — CashPaymentService

## Problem
When recording a RECEIVED cash payment (advance given to a supplier) and then creating a PURCHASE transaction, the available advance showed ₹0.00 even though ₹50,000 had been recorded.

## Root Cause
In `CashPaymentService.createCashPayment()`, the transaction type mapping was backwards:

**Before (line 25):**
```groovy
String txnType = (payment.type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
```

This meant:
- RECEIVED payment → mapped to "SALE" → `advanceBalance += amount` (becomes +50000)
- But `calculateAvailableAdvance()` checks: `if (transactionType == "PURCHASE" && advanceBalance < 0)`
- Since advanceBalance was +50000 (not negative), the condition failed → returned ₹0.00 available

## Solution
Fixed the mapping to correctly associate cash payments with transaction types:

**After (line 25):**
```groovy
String txnType = (payment.type == PaymentType.RECEIVED) ? "PURCHASE" : "SALE"
```

Now:
- RECEIVED payment (we gave advance) → maps to "PURCHASE" → `advanceBalance -= amount` (becomes -50000)
- `calculateAvailableAdvance()` checks: `if (transactionType == "PURCHASE" && advanceBalance < 0)`
- Since advanceBalance is now -50000 (negative), the condition passes → returns ₹50000 available ✓

## Semantics
- **RECEIVED** cash = we gave money to the party = advance for their PURCHASE transactions
- **PAID** cash = they gave money to us = advance for our SALE transactions

This aligns the sign of `advanceBalance` with the transaction type that can use it.
