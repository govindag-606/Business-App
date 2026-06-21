# Advance Balance Sign Convention

## Overview

The `Party.advanceBalance` field uses a **signed convention** to track advance payments and credits given to/received from parties. This field stores both opening balances (historical) and live advances (current).

**This convention is inverted and counterintuitive — this document explains why and how to use it correctly.**

---

## Sign Convention Explained

### Positive Advance Balance (`advanceBalance > 0`)
**Meaning:** "We received advance credit"
- Supplier/buyer gave us advance money
- Opening balance where party owes us (from before app usage)
- **We can use this advance to offset FUTURE PURCHASES from this party**
- Example: Buyer prepaid ₹10,000 → `advanceBalance = +10,000`

### Negative Advance Balance (`advanceBalance < 0`)
**Meaning:** "We gave advance credit"
- We gave supplier/buyer advance money
- Opening balance where we owe them (from before app usage)
- **They can use this advance to offset THEIR FUTURE SALES to us**
- Example: We prepaid supplier ₹5,000 → `advanceBalance = -5,000`

### Zero Balance (`advanceBalance = 0`)
**Meaning:** "No advance outstanding"
- No advance given or received
- All previous advances have been settled

---

## Why This Convention Is Inverted (Key Insight)

The convention appears inverted because it tracks **net credit position**, not cash flow direction.

### Example: PURCHASE Transaction

**Scenario:** Party = Supplier, Transaction Type = PURCHASE

```
Supplier gives us ₹10,000 advance
↓
advanceBalance becomes +10,000  (positive = they gave us advance)
↓
When we create a PURCHASE transaction:
  - We can apply their advance to settle invoice
  - usableAdvance = abs(advanceBalance) = ₹10,000
  - We reduce advanceBalance when we use it
```

**Why positive is usable for PURCHASE:**
- Supplier advanced us money → we owe them goods
- When we buy from them, we can use the advance to reduce what we owe
- Example: Buy ₹15,000 worth → Pay ₹15,000 - ₹10,000 advance = ₹5,000 cash

### Example: SALE Transaction

**Scenario:** Party = Buyer, Transaction Type = SALE

```
Buyer gives us ₹5,000 advance
↓
advanceBalance becomes +5,000  (positive = they gave us advance)
↓
When we create a SALE transaction:
  - Buyer can apply their advance to pay invoice
  - usableAdvance = advanceBalance = ₹5,000  (direct, not abs)
  - We reduce advanceBalance when we use it
```

**Why positive is usable for SALE:**
- Buyer advanced us money → we owe them goods
- When we sell to them, they can use the advance to reduce what they owe
- Example: Sell ₹8,000 worth → Buyer pays ₹8,000 - ₹5,000 advance = ₹3,000 cash

---

## Usable Advance Calculation

### For PURCHASE Transactions

```java
BigDecimal usableAdvance(advanceBalance, type) {
    if (type == PURCHASE) {
        // We can use advance if it's negative (we gave them advance)
        // OR if it's positive (they gave us advance) for this supplier
        return advanceBalance < 0 ? abs(advanceBalance) : 0.0
    }
}
```

**Logic:**
- `advanceBalance < 0` → We gave advance → They can use it to reduce sale invoices
- `advanceBalance > 0` → They gave advance → We can't use it (wrong direction for purchase)

### For SALE Transactions

```java
BigDecimal usableAdvance(advanceBalance, type) {
    if (type == SALE) {
        // We can use advance if it's positive (they gave us advance)
        return advanceBalance > 0 ? advanceBalance : 0.0
    }
}
```

**Logic:**
- `advanceBalance > 0` → They gave advance → We can use it to reduce sale invoices
- `advanceBalance < 0` → We gave advance → We can't use it (wrong direction for sale)

---

## Opening Balance Handling

Opening balances are stored as the first `CashPayment` with `paymentMode = OPENING` for each party.

### Opening Balance Sign Convention

```
PartyService.readOpeningCashPaymentAmount():

if (payment.type == PaymentType.RECEIVED) {
    return +amount  // They owed us opening balance (positive)
} else {
    return -amount  // We owed them opening balance (negative)
}
```

**Example:**
- Party owes us ₹5,000 from before app → Opening balance = +₹5,000
  - CashPayment.type = RECEIVED, CashPayment.amount = ₹5,000
  - Stored in advanceBalance as +₹5,000

- We owe party ₹3,000 from before app → Opening balance = -₹3,000
  - CashPayment.type = PAID, CashPayment.amount = ₹3,000
  - Stored in advanceBalance as -₹3,000

---

## Real-World Examples

### Example 1: Supplier with Positive Advance

```
Supplier "ABC Ltd" gives us ₹50,000 advance
↓
Party.advanceBalance = +50,000

Create PURCHASE transaction (buy ₹80,000 worth):
  - usableAdvance = abs(50,000) = ₹50,000 ✗ WRONG!
  - usableAdvance = 0 ✓ CORRECT (we can't use advance given by supplier)
  
Create SALE transaction (sell ₹30,000 worth):
  - usableAdvance = 50,000 ✓ CORRECT (we can use supplier's advance??) ✗ NO!
  - This supplier can't have SALE transactions (they're a SUPPLIER!)
```

### Example 2: Buyer with Negative Advance

```
Buyer "XYZ Corp" advances us ₹20,000
↓
Party.advanceBalance = +20,000

Create SALE transaction (sell ₹25,000 worth):
  - usableAdvance = 20,000 ✓ CORRECT (buyer can use advance to pay)
  - After applying: advance pays ₹20,000, customer pays ₹5,000 cash
```

### Example 3: Supplier Where We Gave Advance

```
We gave Supplier "ABC Ltd" ₹30,000 advance
↓
Party.advanceBalance = -30,000

Create PURCHASE transaction (buy ₹40,000 worth):
  - usableAdvance = abs(-30,000) = ₹30,000 ✓ CORRECT
  - After applying: we've used ₹30,000 advance, pay ₹10,000 cash
```

---

## Debugging Advance Balance Issues

### Issue: Party can't use advance that seems available

**Symptoms:**
- "Advance amount exceeds available advance" error
- User expects to use advance but system rejects it

**Diagnosis Steps:**

1. **Check sign:**
   ```sql
   SELECT id, name, advanceBalance FROM party WHERE id = ?;
   ```
   - If positive and you're doing PURCHASE → Wrong direction!
   - If negative and you're doing SALE → Wrong direction!

2. **Check transaction type vs party relationship:**
   ```sql
   SELECT t.type, p.type, p.advanceBalance 
   FROM transaction t 
   JOIN party p ON t.party_id = p.id 
   WHERE t.id = ?;
   ```
   - SUPPLIER doing SALE? Invalid party type for transaction type!
   - BUYER doing PURCHASE? Invalid party type for transaction type!

3. **Check if advance is already applied:**
   ```sql
   SELECT COUNT(*) FROM payment_history 
   WHERE transaction_id = ? AND paymentMode = 'ADVANCE';
   ```
   - Only one advance allowed per transaction
   - If already applied, can't apply another

4. **Check opening balance:**
   ```sql
   SELECT * FROM cash_payment 
   WHERE party_id = ? AND paymentMode = 'OPENING';
   ```
   - Opening is immutable after creation
   - Verify it matches your records

### Issue: Advance balance doesn't match expected value

**Symptoms:**
- Balance shows +₹X but should be +₹Y
- Difference is exactly the applied advance amount

**Diagnosis Steps:**

1. **Recalculate from transaction history:**
   ```groovy
   // In PartyService
   party.recalculatePartyBalance(partyId)
   ```

2. **Check all advance payments:**
   ```sql
   SELECT ph.amount, t.type, ph.paymentDate
   FROM payment_history ph
   JOIN transaction t ON ph.transaction_id = t.id
   WHERE t.party_id = ? AND ph.paymentMode = 'ADVANCE'
   ORDER BY ph.paymentDate;
   ```

3. **Check cash payments:**
   ```sql
   SELECT amount, type, paymentMode
   FROM cash_payment
   WHERE party_id = ? AND paymentMode IN ('OPENING', 'ADVANCE')
   ORDER BY paymentDate;
   ```

4. **Verify advance balance calculation:**
   - Opening balance (from OPENING CashPayment, signed)
   - Plus/minus all advances applied to transactions
   - Sum should equal Party.advanceBalance

---

## Code References

### AdvanceBalanceCalculator

```groovy
class AdvanceBalanceCalculator {
    /**
     * Adjust party's advance balance when advance is applied/reversed.
     * 
     * For PURCHASE: advance must be negative (we gave it)
     * For SALE: advance must be positive (they gave it)
     */
    void adjustAdvanceBalance(Party party, String transactionType, 
                               BigDecimal amount, boolean isDebit, 
                               boolean isReversal = false) {
        // Decrease balance when advance is consumed
        // Increase balance when advance is refunded
    }
    
    /**
     * Calculate usable advance for a specific transaction type.
     * 
     * Returns the amount of advance available to apply to a NEW transaction.
     */
    BigDecimal calculateUsableAdvance(Party party, String transactionType) {
        if (transactionType == "PURCHASE") {
            // Use if negative (we gave advance)
            return party.advanceBalance < 0 ? party.advanceBalance.abs() : 0.0
        } else if (transactionType == "SALE") {
            // Use if positive (they gave advance)
            return party.advanceBalance > 0 ? party.advanceBalance : 0.0
        }
    }
}
```

### PartyService

```groovy
class PartyService {
    /**
     * Read opening balance from OPENING CashPayment.
     * Returns signed value: positive = they owe us, negative = we owe them
     */
    private BigDecimal readOpeningCashPaymentAmount(Long partyId) {
        def payment = cashPaymentRepository.findByPartyId(partyId)
            .find { it.paymentMode == "OPENING" }
        if (!payment) return 0.0
        return payment.type == PaymentType.RECEIVED ? payment.amount : -payment.amount
    }
}
```

---

## Summary Table

| Scenario | Advance Sign | PURCHASE Usable | SALE Usable | Notes |
|----------|--------------|-----------------|-------------|-------|
| We gave supplier advance | Negative (-) | ✓ Yes (abs) | ✗ No | Supplier can use on purchases from us |
| Supplier gave us advance | Positive (+) | ✗ No | ✗ N/A | Supplier can't sell to us (party type invalid) |
| We gave buyer advance | Negative (-) | ✗ N/A | ✗ No | Buyer can't buy from us (party type invalid) |
| Buyer gave us advance | Positive (+) | ✗ No | ✓ Yes | Buyer can use on sales to them |
| Opening: They owe us | Positive (+) | ✗ No | ✓ Yes (if buyer) | Similar to "they gave advance" |
| Opening: We owe them | Negative (-) | ✓ Yes (if supplier) | ✗ No | Similar to "we gave advance" |

---

## When to Use What

### Use `Party.advanceBalance` directly when:
- Displaying balance to user (raw value, may need interpretation)
- Querying all-time balance
- Checking if balance is zero

### Use `AdvanceBalanceCalculator.calculateUsableAdvance()` when:
- Creating/updating a transaction
- Validating if advance can be applied
- UI needs "available advance for this transaction"

### Use `readOpeningCashPaymentAmount()` when:
- Separating opening balance from live advances
- Displaying historical vs current position
- Debugging balance mismatch

---

## Tests to Verify Correct Behavior

```groovy
// Test 1: Supplier with positive advance can't use on purchase
party.advanceBalance = 50000  // Positive
usableAdvance = calc.calculateUsableAdvance(party, "PURCHASE")
assert usableAdvance == 0, "Can't use supplier's own advance on purchase"

// Test 2: Supplier where we gave advance can use on purchase
party.advanceBalance = -50000  // Negative
usableAdvance = calc.calculateUsableAdvance(party, "PURCHASE")
assert usableAdvance == 50000, "Can use our advance given to supplier"

// Test 3: Buyer with positive advance can use on sale
party.advanceBalance = 30000  // Positive
usableAdvance = calc.calculateUsableAdvance(party, "SALE")
assert usableAdvance == 30000, "Buyer can use their advance on sale"

// Test 4: Buyer where we gave advance can't use on sale
party.advanceBalance = -30000  // Negative
usableAdvance = calc.calculateUsableAdvance(party, "SALE")
assert usableAdvance == 0, "Can't use our advance given to buyer"
```

---

## FAQ

**Q: Why not just use absolute value and store a flag?**
A: The signed convention allows a single field to represent both direction and magnitude. Opening balance is also stored in the same field, so a flag would add complexity.

**Q: Can a party have both positive and negative balance?**
A: No. A party is either a SUPPLIER, BUYER, or BOTH. If BOTH, only one balance applies (the sum of all transactions/advances). The balance can transition from positive to negative as transactions settle.

**Q: What if opening balance doesn't match the sum of live advances?**
A: That's a data integrity issue. Run `PartyService.recalculatePartyBalance()` to recalculate from all transactions. If mismatch persists, there's a bug in advance adjustment logic.

**Q: Can I modify Party.advanceBalance directly?**
A: **No.** Always use:
- `AdvanceBalanceCalculator.adjustAdvanceBalance()` for transactions
- `AdvanceRefundService.refundAdvance()` for refunds
- `PartyService.recalculatePartyBalance()` for recalculation only

Direct modification breaks audit trail and balance consistency.
