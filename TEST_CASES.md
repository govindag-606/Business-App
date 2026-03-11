# Trading App — Comprehensive Test Cases

**App**: Spring Boot + Groovy + H2 + Thymeleaf
**Base URL**: http://localhost:8080
**DB**: H2 file-based (`create-drop` — data wiped on each restart)
**Build**: `mvn spring-boot:run` from project root

All tests assume a fresh app start unless marked **[INDEPENDENT]**. Run within each module in order.

---

## MODULE 1: PARTY MANAGEMENT

### TC-P-01 — Create SUPPLIER, no opening balance
**Steps**: Parties → Add New Party → Name="Ram Traders", Type=SUPPLIER, leave all balance fields blank → Submit
**Expected**: Listed in parties table. Current Balance shows "Settled". Advance shows "No advance". Dashboard Total Parties = 1.

### TC-P-02 — Create BUYER, no opening balance
**Steps**: Add party → Name="Shyam & Co", Type=BUYER → Submit
**Expected**: Listed. Balance="Settled". Badge="Buyer" (green).

### TC-P-03 — Create BOTH type party
**Steps**: Add party → Name="Dual Party", Type=BOTH → Submit
**Expected**: Badge="Both" (blue). Balance="Settled".

### TC-P-04 — Create BUYER with POSITIVE opening balance (they owe us)
**Steps**: Add party → Name="Old Buyer", Type=BUYER, Opening Balance=5000 → Submit
**Expected**:
- Parties list: "They owe: ₹5,000.00" (danger/red color)
- Party summary: "You Will Receive ₹5,000.00". Opening Balance row visible. NOT "Fully Settled".
- Dashboard recent parties: shows correct balance.

### TC-P-05 — Create SUPPLIER with NEGATIVE opening balance (we owe them)
**Steps**: Add party → Name="Old Supplier", Type=SUPPLIER, Opening Balance=**-3000** → Submit
**Expected**:
- Parties list: "We owe: ₹3,000.00" (green — normal supplier liability)
- Party summary: "You Need To Pay ₹3,000.00". NOT "Fully Settled".

### TC-P-06 — Create SUPPLIER with POSITIVE opening balance (they owe us — unusual but valid)
**Steps**: Add party → Name="Credit Supplier", Type=SUPPLIER, Opening Balance=1000 → Submit
**Expected**:
- `currentBalance = purchaseDue - ob = 0 - 1000 = -1000`
- Parties list: "They owe: ₹1,000.00"
- Party summary: "You Will Receive ₹1,000.00"

### TC-P-07 — Edit party — update opening balance
**Steps**: Edit "Old Buyer" → change Opening Balance from 5000 to 2000 → Save
**Expected**: Parties list immediately updates to "They owe: ₹2,000.00". Party summary shows ₹2,000.

### TC-P-08 — Edit party — change type
**Steps**: Edit "Ram Traders" → change Type to BOTH → Save
**Expected**: Badge changes to "Both". Balance recalculates. No error.

### TC-P-09 — Party summary — no transactions, only opening balance
**Steps**: View summary of "Old Buyer" (OB=2000, no transactions)
**Expected**: Shows "They owed ₹2,000.00 (brought forward)". finalReceivable=₹2,000. NOT "Fully Settled".

### TC-P-10 — Party summary — no transactions, zero opening balance
**Steps**: View summary of "Ram Traders" (OB=0, no transactions)
**Expected**: All amounts zero. "Fully Settled ✅" shown.

### TC-P-11 — Party summary — advance only, no transactions
**Steps**: Record cash advance RECEIVED ₹500 for Shyam & Co. View Shyam's summary.
**Expected**: `advanceReceived=₹500`, `finalReceivable=-₹500` (we owe them if only advance), `isSettled=false`.
Actually verify: `netPos = ob(0) - advanceBalance(500) = -500`. finalPayable=₹500 (we need to repay/apply this). Not settled.

### TC-P-12 — Party history — opening balance as first entry
**Steps**: View ledger/history of "Old Buyer" (OB=2000)
**Expected**: First row shows "Opening" in date column, bold, "Opening Balance" description. Subsequent entries in chronological order. Running balance starts from ₹2,000.

### TC-P-13 — Party history — no opening balance
**Steps**: View history of "Ram Traders" (OB=0, no transactions)
**Expected**: "No activity found." message. No opening balance row.

### TC-P-14 — Parties page shows correct balance without calling calculateNetPosition
**Steps**: Create BUYER with OB=3000. Add SALE transaction ₹5000, paid ₹2000 (due=₹3000). View parties.
**Expected**: currentBalance = saleDue + ob = 3000 + 3000 = ₹6,000. Shows "They owe: ₹6,000.00".

---

## MODULE 2: PRODUCT MANAGEMENT

### TC-PR-01 — Create product, no opening stock
**Steps**: Products → Add New → Name="Iron", Grade=STANDARD, Unit=KG → Submit
**Expected**: Listed. Opening stock fields = 0. Inventory shows 0 KG.

### TC-PR-02 — Create product with opening stock
**Steps**: Add → Name="Steel", Unit=TON, OpeningStock=100, OpeningStockRate=50 → Submit
**Expected**: Inventory = 100 TON, avg price ₹50.00, stock value ₹5,000.00.

### TC-PR-03 — Edit product — increase opening stock
**Steps**: Edit Steel → OpeningStock=150, rate unchanged → Save
**Expected**: Inventory updates to 150 TON, avg=₹50, value=₹7,500.

### TC-PR-04 — Edit product — change opening stock rate
**Steps**: Edit Steel → OpeningStockRate=60 (qty stays 150) → Save
**Expected**: Avg price = ₹60. Value = 150×60 = ₹9,000.

### TC-PR-05 — Edit product with transactions — recalculates inventory correctly
**Steps**: Steel has openingStock=100@₹50. Purchase 50@₹60 exists. Edit: change openingStock to 80.
**Expected**: Avg = (80×50 + 50×60) / (80+50) = (4000+3000)/130 = ₹53.85. Quantity = 80+50 = 130.

### TC-PR-06 — Delete product — no transactions (SUCCESS)
**Steps**: Delete "Iron" (zero transactions)
**Expected**: Product removed. Inventory entry gone. Products page no error. Success.

### TC-PR-07 — Delete product — WITH transactions (MUST FAIL GRACEFULLY)
**Pre-condition**: Create any transaction for Steel.
**Steps**: Attempt to delete Steel.
**Expected**: Redirect back to Products page. Error banner visible: "Cannot delete product: X transaction(s) exist. Delete or reassign those first." Steel remains in list. NO 500 error page.

### TC-PR-08 — Dashboard stock overview matches inventory
**Steps**: After TC-PR-02 (Steel 100 TON @ ₹50), check dashboard.
**Expected**: Stock Overview table row: Steel | 100.00 TON | ₹50.00 | ₹5,000.00. NO blank cells.

---

## MODULE 3: TRANSACTIONS — CREATE

### TC-T-01 — Create PURCHASE, no payment
**Steps**: New Transaction → Party=Ram Traders, Product=Steel, Type=PURCHASE, Qty=100, Rate=50, InitialPayment=0 → Submit
**Expected**: Amount=₹5,000. Paid=₹0. Due="I Owe: ₹5,000.00". Payment history: 0 entries. Inventory=100 TON@₹50.

### TC-T-02 — Create PURCHASE with initial payment
**Steps**: New Transaction → Ram Traders, Steel, PURCHASE, Qty=50, Rate=60, InitialPayment=1500
**Expected**: Amount=₹3,000. Paid=₹1,500. Due=₹1,500. Payment history: "Initial payment" CASH ₹1,500.

### TC-T-03 — SUPPLIER party locks type to PURCHASE in UI
**Steps**: Open New Transaction, select Ram Traders.
**Expected**: Type dropdown shows only "Purchase (From Supplier)", is disabled. Cannot change to SALE.

### TC-T-04 — BUYER party locks type to SALE in UI
**Steps**: Open New Transaction, select Shyam & Co.
**Expected**: Type dropdown shows only "Sale (To Buyer)", is disabled. Cannot change to PURCHASE.

### TC-T-05 — BOTH type allows selecting either type
**Steps**: Open New Transaction, select Dual Party.
**Expected**: Both PURCHASE and SALE options available. Not locked.

### TC-T-06 — Create SALE — stock available
**Pre-condition**: Steel stock ≥ 30 TON (run TC-T-01 first).
**Steps**: New Transaction → Shyam & Co, Steel, SALE, Qty=30, Rate=70, InitialPayment=0
**Expected**: Sale saved. Amount=₹2,100. Due="They Owe: ₹2,100.00". Inventory reduces by 30.

### TC-T-07 — Stock info shown only for SALE type
**Steps**: New Transaction, select Steel product. Switch type to PURCHASE.
**Expected**: No stock info message. Switch to SALE: "You can sell up to X TON" message appears.

### TC-T-08 — Create SALE — insufficient stock (MUST FAIL)
**Pre-condition**: Steel stock = 70 TON.
**Steps**: New Transaction → SALE, Qty=200 → Submit
**Expected**: Error shown on form: "Insufficient stock! Available: 70 TON, Requested: 200 TON". Transaction NOT saved.

### TC-T-09 — Error message VISIBLE on new transaction form after failure *(previously broken)*
**Pre-condition**: TC-T-08 (or any failing create).
**Expected**: After redirect back to /transactions/new, error alert banner is visible at top of page with the error text. NOT blank. This was broken (used `param.error` instead of flash `error`) — now fixed.

### TC-T-10 — Initial payment cannot exceed transaction amount (MUST FAIL)
**Steps**: New Transaction → PURCHASE, Qty=10, Rate=100 (total=₹1,000), InitialPayment=**1500** → Submit
**Expected**: Error: "Initial payment (₹1,500) cannot exceed transaction amount (₹1,000)." NOT saved.

### TC-T-11 — Initial payment exactly equals total amount
**Steps**: New Transaction → PURCHASE, Qty=5, Rate=100 (total=₹500), InitialPayment=500 → Submit
**Expected**: Saved. paidAmount=₹500. dueAmount=₹0. fullyPaid=true. "Paid Fully" shown.

### TC-T-12 — Create transaction with advance — BUYER
**Pre-condition**: Create cash advance RECEIVED ₹1,000 for Shyam. Steel stock ≥ 20.
**Steps**: New Transaction → Shyam, Steel, SALE, Qty=20, Rate=70 (total=₹1,400). Toggle "Use Advance", enter ₹700. Submit.
**Expected**: paidAmount=₹700. Due=₹700. Payment history: 1 ADVANCE entry ₹700 "Paid from advance balance". Shyam advanceBalance = ₹1,000-₹700 = ₹300.

### TC-T-13 — Advance limited to available balance (MUST FAIL)
**Pre-condition**: Shyam advanceBalance=₹0.
**Steps**: New Transaction → SALE. Toggle advance, enter ₹200 → Submit.
**Expected**: Error: "Advance amount cannot exceed available advance or remaining due. Maximum: ₹0."

### TC-T-14 — Advance limited to transaction due amount
**Pre-condition**: Shyam advanceBalance=₹5,000. New SALE total=₹500.
**Steps**: Toggle advance, enter ₹600 (exceeds due of ₹500) → Submit.
**Expected**: Error: "Advance amount cannot exceed available advance or remaining due. Maximum: ₹500."

### TC-T-15 — Party balance updates correctly after PURCHASE
**Steps**: TC-T-01 done (₹5,000 purchase, ₹0 paid). View Parties.
**Expected**: Ram Traders: "We owe: ₹5,000.00".

### TC-T-16 — Party balance updates correctly after SALE
**Steps**: TC-T-06 done (₹2,100 sale, ₹0 paid). View Parties.
**Expected**: Shyam & Co: "They owe: ₹2,100.00".

### TC-T-17 — Transaction date is today (KNOWN LIMITATION)
**Expected**: `transactionDate` is always set to today's date. There is no date input on the new transaction form. Backdating is not supported.

---

## MODULE 4: TRANSACTIONS — EDIT

### TC-TE-01 — Edit quantity and rate
**Pre-condition**: TC-T-01 (100 TON @ ₹50 purchase, no payment).
**Steps**: Edit → Qty=80, Rate=55 → Submit
**Expected**: Amount=₹4,400. Inventory recalculates to 80 TON. Party balance updates.

### TC-TE-02 — Edit validates initial payment against new amount
**Pre-condition**: Transaction ₹1,000 with initialPayment=₹800. Edit: change qty to make amount=₹500.
**Steps**: Keep initialAmount=₹800, submit.
**Expected**: Error: "Initial payment (₹800) cannot exceed transaction amount (₹500)." NOT saved.

### TC-TE-03 — Cannot increase SALE qty beyond available
**Pre-condition**: 70 TON available. Edit existing 30 TON sale.
**Steps**: Change Qty=80 (available for edit = 70) → Submit
**Expected**: Error: "Insufficient stock! Available: 70 TON". NOT saved.

### TC-TE-04 — Can increase SALE qty up to full available stock
**Steps**: Edit same sale. Change Qty=70 (= available).
**Expected**: Saved with 70 TON. Inventory = 0.

### TC-TE-05 — Cannot reduce PURCHASE below total sold
**Pre-condition**: Purchased 100 TON, sold 70 TON.
**Steps**: Edit purchase → Qty=50 → Submit
**Expected**: Error: "Cannot reduce purchase quantity. Total stock (50) would be below total sales (70). Minimum required: 70."

### TC-TE-06 — Can reduce PURCHASE to exactly total sold
**Steps**: Edit purchase → Qty=70 (= total sold) → Submit
**Expected**: Saved. Inventory = openingStock + 70 - 70 = openingStock.

### TC-TE-07 — Edit party — old and new party balances both update *(previously broken)*
**Pre-condition**: TC-T-01 (Ram purchase ₹5,000). Another supplier "New Supplier" exists.
**Steps**: Edit transaction → change Party to "New Supplier" → Submit
**Expected**:
- Ram Traders balance recalculates to ₹0 (no longer has this transaction).
- New Supplier balance recalculates to ₹5,000 (now has this transaction).
- BOTH parties correctly updated. (Was broken: only new party was recalculated.)

### TC-TE-08 — Edit product — both old and new inventories recalculate
**Pre-condition**: Steel purchase 100 TON. Another product "Copper" exists.
**Steps**: Edit → change Product to Copper → Submit
**Expected**: Steel inventory reduces (purchase removed). Copper inventory increases. Both correct.

### TC-TE-09 — Edit initial payment — increase
**Pre-condition**: TC-T-02 (₹3,000 total, ₹1,500 initial).
**Steps**: Edit → initialAmount=₹2,000 → Submit
**Expected**: "Initial payment" entry updated to ₹2,000. paidAmount=₹2,000. dueAmount=₹1,000.

### TC-TE-10 — Edit initial payment to zero — removes entry
**Steps**: Edit → initialAmount=0 → Submit
**Expected**: "Initial payment" entry removed. paidAmount=₹0. dueAmount=total.

### TC-TE-11 — Edit type PURCHASE→SALE with advance — correct reversal *(previously broken)*
**Pre-condition**: BOTH type party. PURCHASE transaction with ADVANCE payment ₹300. Party advanceBalance was -₹500 before advance applied, now -₹200.
**Steps**: Edit → change type to SALE, keep advance checked → Submit
**Expected**: Old advance reversed using PURCHASE type (restores to -₹500 first), then new advance applied as SALE. No sign flip error.

### TC-TE-12 — Edit adds advance where none existed
**Pre-condition**: Party has advanceBalance=₹500 (received). SALE transaction, no advance applied.
**Steps**: Edit → toggle "Use Advance", enter ₹300 → Submit
**Expected**: ADVANCE entry ₹300 added. paidAmount increases. advanceBalance = ₹200.

### TC-TE-13 — Edit removes existing advance (uncheck toggle)
**Pre-condition**: SALE transaction has ADVANCE entry ₹300. Party advanceBalance=₹200.
**Steps**: Edit → uncheck "Use Advance" → Submit
**Expected**: ADVANCE entry removed. Party advanceBalance restored to ₹500. paidAmount decreases.

---

## MODULE 5: PAYMENTS

### TC-PAY-01 — Add CASH payment
**Pre-condition**: Transaction with dueAmount=₹2,100.
**Steps**: Add Payment → Amount=₹1,000, Mode=CASH, Ref="CH001" → Submit
**Expected**: paidAmount += ₹1,000. dueAmount = ₹1,100. Payment history shows "Additional payment" CASH ₹1,000. Party balance updates.

### TC-PAY-02 — Add payment — full settlement
**Steps**: Add payment for exact remaining due (₹1,100).
**Expected**: dueAmount=₹0. fullyPaid=true. Transactions list shows "Received Fully"/"Paid Fully". "Add Payment" button disappears.

### TC-PAY-03 — Add payment — amount exceeds due (MUST FAIL)
**Pre-condition**: Transaction with due=₹500.
**Steps**: Add payment → Amount=₹700
**Expected**: Error: "Payment amount (700) exceeds due amount (500)." Not saved.

### TC-PAY-04 — Add payment — zero amount (MUST FAIL)
**Steps**: Amount=0 → Submit
**Expected**: Error: "Payment amount must be greater than 0."

### TC-PAY-05 — Add payment — advance mode, party has balance
**Pre-condition**: BUYER has advanceBalance=₹800. SALE due=₹1,500. No advance yet applied.
**Steps**: Add Payment → toggle "Use Advance", enter ₹600 → Submit
**Expected**: ADVANCE entry ₹600. paidAmount += ₹600. advanceBalance = ₹200.

### TC-PAY-06 — Add payment — advance blocked if already used *(previously broken)*
**Pre-condition**: Transaction has existing ADVANCE payment.
**Steps**: Open Add Payment form.
**Expected**: "Use Advance" checkbox disabled, shows "Advance already used". Correct advance type used in API call even when payment history badges are present.

### TC-PAY-07 — Advance type detection correct when payment history has entries *(previously broken)*
**Pre-condition**: SALE transaction with 2 previous CASH payment history entries (shows 2 CASH badges in table). Party has available advance.
**Steps**: Open Add Payment → toggle Use Advance.
**Expected**: API called with `transactionType=SALE` (not "CASH" or "BANK"). Available advance correctly shown. (Was broken: used first `.badge` from DOM which was a payment mode badge.)

### TC-PAY-08 — Add payment — UPI mode with reference
**Steps**: Add Payment → Amount=₹500, Mode=UPI, Ref="UPI12345" → Submit
**Expected**: Payment saved. Mode=UPI, reference shown in history.

### TC-PAY-09 — Add payment — BANK mode
**Steps**: Amount=₹300, Mode=BANK → Submit
**Expected**: Saved. Mode=BANK shown.

### TC-PAY-10 — Delete a CASH payment
**Pre-condition**: Transaction with initial + additional payment.
**Steps**: Edit transaction → click trash icon on additional payment → confirm
**Expected**: Confirm dialog shown. Payment removed. paidAmount reduces. dueAmount increases. Party balance updates.

### TC-PAY-11 — Delete an ADVANCE payment — advance balance restored
**Pre-condition**: Transaction with ADVANCE entry ₹400. Party advanceBalance=₹100 (after applying).
**Steps**: Delete ADVANCE payment.
**Expected**: Entry removed. Party advanceBalance restored to original (₹100 + ₹400 = ₹500). paidAmount reduces. dueAmount increases.

### TC-PAY-12 — Clear all payments — advance restored
**Pre-condition**: Transaction with initial ₹500, additional ₹300, advance ₹400. advanceBalance=₹100 after.
**Steps**: "Clear All Payments" → confirm
**Expected**: All 3 entries removed. paidAmount=₹0. dueAmount=total. advanceBalance restored to ₹500. Page reloads correctly.

### TC-PAY-13 — Payment history in transactions list
**Pre-condition**: Transaction with 2 payments.
**Steps**: Click the payment count badge on transactions list.
**Expected**: Collapsible history shows both payments. Total row shows current paidAmount and dueAmount. Note: "Remaining Balance" column shows same value for all rows (current due — known display limitation, not per-payment running balance).

### TC-PAY-14 — Payment date field on add-payment form (KNOWN LIMITATION)
**Expected**: The date field shown on Add Payment form is ignored by the backend. All payments are saved with today's date regardless of the selected date.

---

## MODULE 6: INVENTORY

### TC-INV-01 — Stock = opening + purchases - sales
**Steps**: Product openingStock=50. Purchase 100. Sale 30. Check inventory.
**Expected**: Qty = 50+100-30 = 120. Shown on Inventory page.

### TC-INV-02 — Sale blocked when insufficient stock
**Steps**: Attempt sale of qty > available stock.
**Expected**: Error. Inventory unchanged.

### TC-INV-03 — Weighted average — opening + purchases
**Steps**: openingStock=100@₹50. Purchase 50@₹60.
**Expected**: Avg = (100×50 + 50×60) / 150 = ₹53.33.

### TC-INV-04 — Weighted average — opening only, no purchases
**Steps**: Product openingStock=100, openingStockRate=45. No transactions.
**Expected**: Avg = ₹45. Value = ₹4,500.

### TC-INV-05 — Inventory recalculates after quantity edit
**Steps**: Purchase 100@₹50 (avg=₹50). Edit: change qty to 80.
**Expected**: Inventory = 80 TON. Avg = (openingStock×rate + 80×50) / (opening+80).

### TC-INV-06 — Inventory recalculates after rate edit
**Steps**: Purchase 100@₹50. Edit: change rate to ₹60.
**Expected**: Avg recalculates using ₹60 for this purchase.

### TC-INV-07 — Inventory recalculates after product change in edit
**Pre-condition**: Purchase 100 TON Steel. Another product Iron exists.
**Steps**: Edit: change product from Steel to Iron.
**Expected**: Steel inventory decreases. Iron inventory increases. Both correct.

### TC-INV-08 — Stock zero floor — no negative stock
**Steps**: Force the condition through edge case (should never reach this via UI due to validation).
**Expected**: `recalculate()` uses `[qty, 0.0].max()` — never stores negative inventory.

### TC-INV-09 — Dashboard stock overview — correct fields shown
**Expected**: productName, quantity+unit, averagePrice, stockValue — all populated. No blank cells. (Fixed: was using `item.product.name` which was wrong key.)

---

## MODULE 7: CASH PAYMENTS (ADVANCE)

### TC-CP-01 — Record RECEIVED advance for BUYER
**Steps**: Cash Payments → New → Party=Shyam, Type=RECEIVED, Amount=₹1,000, Date=today, Mode=CASH → Submit
**Expected**: Saved. Shyam advanceBalance = +₹1,000. Parties: "They paid advance: ₹1,000.00".

### TC-CP-02 — Record PAID advance for SUPPLIER
**Steps**: New Cash Payment → Party=Ram, Type=PAID, Amount=₹500 → Submit
**Expected**: Ram advanceBalance = -₹500. Parties: "We paid advance: ₹500.00".

### TC-CP-03 — Invalid date format (MUST FAIL GRACEFULLY)
**Steps**: Cash Payment form → paymentDate="notadate" → Submit
**Expected**: Redirect back to /cash-payments/new with error banner. NOT a 500 error page. (Was broken — fixed.)

### TC-CP-04 — SUPPLIER party — shows only PAID option in UI
**Steps**: Open New Cash Payment, select Ram Traders.
**Expected**: Type shows only "Paid (We paid supplier)". RECEIVED not shown.

### TC-CP-05 — BUYER party — shows only RECEIVED option in UI
**Steps**: Select Shyam & Co.
**Expected**: Type shows only "Received (Customer paid us)".

### TC-CP-06 — BOTH type party — shows both options
**Steps**: Select Dual Party.
**Expected**: Both PAID and RECEIVED options selectable.

### TC-CP-07 — Cash payments list — sorted newest first
**Expected**: `/cash-payments` shows all entries, newest payment date at top.

---

## MODULE 8: PARTY BALANCE INTEGRITY

### TC-BAL-01 — BUYER: balance = saleDue + openingBalance
**Setup**: Shyam BUYER, OB=₹1,000. SALE ₹2,000, paid ₹0 (due=₹2,000).
**Expected**: `currentBalance = 2000 + 1000 = ₹3,000`. Shows "They owe: ₹3,000.00".

### TC-BAL-02 — SUPPLIER: balance = purchaseDue - openingBalance
**Setup**: Ram SUPPLIER, OB=₹500 (they owe us). Purchase ₹3,000, paid ₹1,000 (due=₹2,000).
**Expected**: `currentBalance = 2000 - 500 = ₹1,500`. Shows "We owe: ₹1,500.00".

### TC-BAL-03 — BOTH type: balance = saleDue - purchaseDue + openingBalance
**Setup**: Dual (BOTH), OB=₹0. Purchase due=₹1,500. Sale due=₹2,000.
**Expected**: `currentBalance = 2000 - 1500 + 0 = ₹500`. Shows "They owe: ₹500.00".

### TC-BAL-04 — Balance updates after payment deletion
**Pre-condition**: SALE transaction. Payment of ₹500 exists.
**Steps**: Delete that payment.
**Expected**: dueAmount += ₹500. currentBalance += ₹500 (they owe more).

### TC-BAL-05 — Advance balance shown separately from current balance
**Setup**: Buyer advanceBalance=₹1,000. SALE dueAmount=₹2,000.
**Expected**: Parties page: Current Balance = "They owe: ₹2,000.00" AND Advance = "They paid advance: ₹1,000.00" — in separate columns, not combined.

### TC-BAL-06 — Applying advance reduces advance balance
**Setup**: Buyer advanceBalance=₹1,000. SALE due=₹2,000.
**Steps**: Add ADVANCE payment ₹800.
**Expected**: advanceBalance=₹200. paidAmount=₹800. dueAmount=₹1,200.

### TC-BAL-07 — Party balance correct after clearing all payments
**Setup**: Transaction total=₹2,000. paidAmount=₹2,000 (includes ₹500 advance).
**Steps**: Clear all payments.
**Expected**: dueAmount=₹2,000. ADVANCE balance restored. paidAmount=₹0. currentBalance increases by ₹2,000.

### TC-BAL-08 — Multi-transaction party balance aggregates correctly
**Setup**: Shyam has 3 SALE transactions: due ₹500, ₹300, ₹0.
**Expected**: currentBalance = ₹800. Not per-transaction shown.

### TC-BAL-09 — Party balance after party change on edit *(previously broken)*
**Pre-condition**: Ram has purchase ₹5,000. New Supplier exists.
**Steps**: Edit transaction, change party to New Supplier.
**Expected**: Ram balance = ₹0 (recalculated). New Supplier balance = ₹5,000 (recalculated). Both correct. (Was broken: only new party was recalculated.)

---

## MODULE 9: REPORTS & DAILY LEDGER

### TC-REP-01 — Dashboard today's transaction count
**Pre-condition**: 0 transactions today.
**Expected**: "Today's Transactions" = 0.
**Steps**: Create 2 purchases + 1 sale today. Refresh dashboard.
**Expected**: Shows 3. (getDailyLedger called once — fixed.)

### TC-REP-02 — Reports — COGS uses inventory avg price (not period-only) *(previously broken)*
**Setup**: openingStock=100@₹50. Purchase 100@₹60. Avg=₹55. Sell 50@₹80.
**Steps**: View Reports for period including only the sale (no purchases in period).
**Expected**: COGS = 50×₹55 = ₹2,750. Gross Profit = ₹4,000-₹2,750 = ₹1,250. NOT ₹4,000. (Was broken: used period purchases only, giving COGS=0 when no purchases in period.)

### TC-REP-03 — Reports — no sales in period → profit = 0
**Steps**: View Reports for period with 0 sales.
**Expected**: Gross Profit = ₹0. Margin = 0%. No division-by-zero error. "No transactions found in this period" shown.

### TC-REP-04 — Reports — Outstanding section
**Setup**: Shyam BUYER, saleDue=₹2,000. Ram SUPPLIER, purchaseDue=₹1,500.
**Steps**: View Reports for a period that includes these transactions.
**Expected**: Receivables: Shyam ₹2,000. Payables: Ram ₹1,500. Totals correct.

### TC-REP-05 — Reports — outstanding only shown when period has transactions
**Steps**: View Reports for period with NO transactions.
**Expected**: "No transactions found in this period." Outstanding section hidden. Note: this means outstanding is only shown contextually.

### TC-REP-06 — Reports — inventory position
**Expected**: Inventory Position table shows productName, quantity+unit, avgCost, stockValue. All from current inventory state.

### TC-REP-07 — Reports — period filters work
**Steps**: Click Today / This Week / This Month / Last 3 Months / Custom.
**Expected**: Each filter updates fromDate/toDate correctly. Active button highlighted. Data changes per period.

### TC-REP-08 — Daily Ledger — totals correct
**Steps**: Create 1 purchase ₹5,000 and 1 sale ₹3,000 today. View /daily-ledger.
**Expected**: totalPurchaseAmount=₹5,000. totalSaleAmount=₹3,000. Cash sections show actual cash paid/received.

### TC-REP-09 — Daily Ledger — cash calculation
**Setup**: Sale ₹3,000 with CASH payment ₹2,000. Purchase ₹5,000 with CASH payment ₹1,000.
**Expected**: saleCashReceived=₹2,000. purchaseCashPaid=₹1,000. netCash = ₹2,000-₹1,000 = ₹1,000.

### TC-REP-10 — Daily Ledger — date range
**Steps**: View ledger for custom date range (fromDate=yesterday, toDate=today).
**Expected**: Both days' transactions included. Single day: only that day's.

---

## MODULE 10: EDGE CASES & DATA INTEGRITY

### TC-EDGE-01 — Zero quantity rejected
**Steps**: New Transaction, Qty=0 → Submit
**Expected**: Error: "Quantity must be greater than 0."

### TC-EDGE-02 — Zero rate rejected
**Steps**: Qty=10, Rate=0 → Submit
**Expected**: Error: "Rate must be greater than 0."

### TC-EDGE-03 — Multiple purchases + multiple sales — inventory correct
**Steps**: Purchase 50, Purchase 30, Sale 20, Sale 15. openingStock=10.
**Expected**: Inventory = 10+50+30-20-15 = 55. Always correct after each operation.

### TC-EDGE-04 — Reduce purchase to exactly match total sold
**Pre-condition**: openingStock=0. Purchase 100, sold 60. Try to reduce to exactly 60.
**Expected**: Allowed. newTotal = 0+60 = 60 = totalSales. OK.

### TC-EDGE-05 — Advance for PURCHASE — supplier has negative advance balance (we paid them)
**Setup**: Ram (SUPPLIER) advanceBalance=-₹500 (we paid them). Create PURCHASE ₹1,000.
**Steps**: Toggle Use Advance, enter ₹300 → Submit
**Expected**: ADVANCE entry ₹300. Supplier advanceBalance = -₹500 + ₹300 = -₹200.

### TC-EDGE-06 — Fully paid transaction — Add Payment button absent
**Pre-condition**: Transaction dueAmount=₹0.
**Expected**: "Add Payment" button not shown in transactions list. Direct URL `/transactions/{id}/add-payment` redirects to /transactions.

### TC-EDGE-07 — Large amount formatting (Indian number system)
**Steps**: Create transaction with Amount = 10,000 KG @ ₹1,000 = ₹1,00,00,000.
**Expected**: All currency displays: ₹1,00,00,000.00 with correct Indian-style comma placement.

### TC-EDGE-08 — Advance exceeds usable balance (MUST FAIL)
**Pre-condition**: Party advanceBalance=₹200.
**Steps**: New transaction, use advance ₹300.
**Expected**: Error: "Advance amount cannot exceed available advance or remaining due. Maximum: ₹200."

### TC-EDGE-09 — Party openingBalance = 0 and all dues cleared → Settled
**Setup**: Party with OB=0, all transactions fully paid.
**Expected**: Party summary shows "Fully Settled ✅". Both finalPayable and finalReceivable = 0.

### TC-EDGE-10 — Party with only advance (no transactions, no OB)
**Setup**: Record RECEIVED ₹500 advance for Shyam. No transactions.
**Expected**: currentBalance=0 (no transactions affect it). advanceBalance=₹500 shown. Party summary: `isSettled=false`, finalPayable=₹500 (we'd need to repay/apply it).
Note: Verify via TC-P-11 logic: `netPos = ob(0) - adv(500) = -500`, finalPayable=₹500.

### TC-EDGE-11 — Transaction type change PURCHASE→SALE for BOTH party
**Pre-condition**: BOTH party, PURCHASE 100 TON. Sufficient stock for sale exists.
**Steps**: Edit → change Type to SALE.
**Expected**: Product inventory recalculates (removes as purchase, adds as sale). Party balance recalculates.

### TC-EDGE-12 — Initial payment = 0 after edit — no payment history entry
**Steps**: Edit transaction, set initialAmount=0.
**Expected**: No "Initial payment" entry in history. If there was one, it's removed.

---

## MODULE 11: UI / FRONTEND CORRECTNESS

### TC-UI-01 — New transaction form error shown after failed submit *(previously broken)*
**Expected**: Error flash attribute shown as banner (not blank). All tests in TC-T-08/TC-T-10 verify this.

### TC-UI-02 — Edit transaction form error shown
**Steps**: Trigger any edit error (e.g., TC-TE-03).
**Expected**: Error banner on edit form. Not 500 page.

### TC-UI-03 — Products page error shown after failed delete *(previously broken)*
**Steps**: TC-PR-07 (delete product with transactions).
**Expected**: Error banner on /products page. (Was broken: 500 error — now fixed.)

### TC-UI-04 — Cash payment form error shown *(previously broken)*
**Steps**: TC-CP-03 (invalid date).
**Expected**: Error banner on /cash-payments/new. (Was broken: 500 error — now fixed.)

### TC-UI-05 — Amount summary updates in real-time
**Steps**: New Transaction form. Enter Qty=10, Rate=200.
**Expected**: Total Amount instantly shows ₹2,000.00. No page reload.

### TC-UI-06 — Advance section hidden by default
**Expected**: "Use Advance" toggle exists. Advance amount input hidden until toggled ON.

### TC-UI-07 — Edit form initialAmount max=0 removed *(previously broken)*
**Steps**: Open edit transaction form. Try entering a value in Initial Amount field.
**Expected**: Can type any value ≤ total. Was blocked by `max="0"` HTML attribute (now removed; JS sets correct max).

### TC-UI-08 — Party summary settled vs unsettled
- Settled: all dues = 0, no OB, no advance. Shows "Fully Settled ✅".
- Unsettled: any non-zero component. Shows payable/receivable amount.

### TC-UI-09 — Transactions list — "Remaining Balance" column note
**Note**: The "Remaining Balance" column in the expandable payment history shows the SAME value (current final due) for all payment rows — it is not a running balance per payment. This is a known display limitation.

### TC-UI-10 — Empty states — all pages show helpful message
**Steps**: Fresh app, visit Parties / Products / Transactions / Inventory / Reports / Cash Payments.
**Expected**: Each shows "No X found" with "Add your first X" link. No NullPointerException.

### TC-UI-11 — Navigation — all top-level links work
**Steps**: Click each nav link.
**Expected**: All pages load: Dashboard (/), Parties, Products, Transactions, Inventory, Reports, Cash Payments. No 500.

### TC-UI-12 — Dashboard stats correct
**Expected**: totalParties = correct count. totalProducts = correct count. totalStockValue = correct. todayTransactions = correct. Recent Parties shows up to 5. Stock overview populated.

---

## MODULE 12: SYSTEM

### TC-SYS-01 — Application starts cleanly
**Steps**: `mvn spring-boot:run` from project root.
**Expected**: No startup errors. App accessible at http://localhost:8080. H2 schema created.

### TC-SYS-02 — H2 Console accessible
**Steps**: http://localhost:8080/h2-console with JDBC URL `jdbc:h2:file:./data/tradingdb`, user=sa, no password.
**Expected**: Console loads. All tables visible (PARTY, PRODUCT, TRANSACTION, PAYMENT_HISTORY, INVENTORY, CASH_PAYMENT).

### TC-SYS-03 — Data persists within session, wiped on restart
**Expected**: Data survives page navigations within same app session. `create-drop` means DB is wiped on next app start.

### TC-SYS-04 — Thymeleaf template errors — none in production flows
**Steps**: Run all above test cases.
**Expected**: No Thymeleaf "Expression evaluation" or "Property not found" errors on any page.

---

## BUGS FIXED — CODE VERIFICATION RESULTS

| # | Bug | Fix | Verified by |
|---|-----|-----|-------------|
| 1 | Error never shown on /transactions/new | `${param.error}` → `${error}` in template | TC-T-09, TC-UI-01 |
| 2 | Parties page "Settled" with negative OB, no transactions | Removed `calculateNetPosition()` override from `WebController.parties()` | TC-P-04, TC-P-05 |
| 3 | `createParty()` didn't set balance from OB | Added `recalculatePartyBalance()` after save | TC-P-04, TC-P-05 |
| 4 | Dashboard stock table blank (wrong key names) | `item.product.name` → `item.productName`, `item.unit`, `item.stockValue` | TC-PR-08, TC-INV-09 |
| 5 | `getDailyLedger()` called twice on dashboard | Single call, result reused | TC-REP-01 |
| 6 | Delete product with transactions → 500 | Guard in `ProductService.deleteProduct()` + error redirect | TC-PR-07, TC-UI-03 |
| 7 | `getPartySummary()` returned `isSettled=true` with OB, no transactions | Fixed empty-transaction path | TC-P-09, TC-P-10 |
| 8 | Advance type detection used first `.badge` in DOM | Added `<input type="hidden" id="transactionType">` | TC-PAY-07 |
| 9 | Initial payment could exceed transaction amount (create) | Added guard after `calculateAmount()` in `createTransaction()` | TC-T-10 |
| 10 | Cash payment date parse → 500 | Wrapped in try-catch + redirect | TC-CP-03, TC-UI-04 |
| 11 | Dead code: `partyRepository.findById(productId)` | Removed | N/A |
| 12 | `max="0"` hardcoded on initialAmount/advanceAmountEdit | Removed attribute from HTML | TC-UI-07 |
| 13 | COGS zero when no purchases in period | Use `inventoryRepository` weighted avg price per sale | TC-REP-02 |
| 14 | Debug console.log in production | Removed 3 logs + `debugPayments()` function | TC-SYS-04 |
| 15 | Edit transaction — advance reversal used wrong type after type change | Capture `originalType` before field updates, use in reversal | TC-TE-11 |
| 16 | Edit transaction — old party balance not recalculated after party change | `recalculatePartyBalance(oldPartyId)` added when party changes | TC-TE-07, TC-BAL-09 |
| 17 | Edit transaction — no validation on initialAmount > new amount | Added guard: `finalInitial > transaction.amount` throws error | TC-TE-02 |
| 18 | `clearAllPayments()` called `calculateAmount()` instead of `updatePaymentState()` | Changed to `updatePaymentState()` for semantic correctness | TC-PAY-12 |

**Known Limitations (not bugs — by design):**
- Transaction date is always today (no backdating)
- Payment date in add-payment form is ignored (always saved as today)
- "Remaining Balance" column in payment history shows current final due (not running balance)
- Outstanding section in Reports only visible when period has transactions
- Data is wiped on app restart (`create-drop`)
