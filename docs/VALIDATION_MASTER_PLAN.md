# Frontend-Backend Validation Synchronization Plan

**Status (2026-12-26, code at 48a6e3a): mostly implemented, not complete.** Left: `max` on the
invoice payment amount, phone format check in the backend, cash description min length in the
backend, some unused or unadded validator helpers, and tests for them. Tests were not run for this check.

Paths: templates under `src/main/resources/templates/`, Groovy under `src/main/groovy/com/trading/app/`.

## Philosophy
- **Minimal approach**: HTML5 attributes only (required, min, max, pattern, step, type)
- **No complex JS**: Keep frontend simple, fail-first principle
- **Backend-driven**: Backend is source of truth and should always validate (gaps below)
- **Consistent**: Same patterns across all forms

## Strategy
1. **Frontend**: Add HTML5 validation attributes to match backend rules
2. **Backend**: Strengthen validators where loose, add missing checks
3. **Keep existing patterns**: Don't rewrite what works

---

## VALIDATION RULES AUDIT (current state)

### ✅ Aligned
- **transaction-form.html**: quantity/rate `min` (:109, :116) ← `validateQuantity`/`validateRate` (service/TransactionService.groovy:95-96)
- **party-form.html**: name min/max (:31), GSTIN pattern (:117) ← `validateParty`/`validateGstin` (util/InputValidator.groovy:65, :97)
- **product-form.html**: name min/max (:37), numeric `min`/`max` (:58-107) ← entity/Product.groovy:29
- **account-form.html**: name min/max (:64), IFSC pattern (:129) ← entity/account/Account.groovy:31, :66
- **cash-payment-form.html**: description min/max (:119), amount `min="1"` (:94) ← controller/CashPaymentController.groovy:78-82
- **expense-form.html**: description min/max (:74), date `max` today (:33) ← entity/Expense.groovy:26, :38

### ⚠️ Gaps
- **transaction-payment-form.html**: `paymentAmount` has no `max` (:134-135); backend rejects over-due (service/PaymentService.groovy:106-107)
- **cash-payment-form.html**: backend has no 3-char minimum on description; remarks textarea has no `maxlength` (:127), backend caps at 500 (CashPaymentController.groovy:83)
- **firm-settings-form.html**: phone pattern (:114) and `type="email"` (:123) have no backend format check, only length (controller/SettingsController.groovy:62)
- **party-form.html**: phone pattern (:72) has no backend format check, only max 15 (entity/party/Party.groovy:33)

---

## IMPLEMENTATION TASKS

### Phase 1: Frontend Updates (HTML5 Attributes Only)

| Task | Item | Status |
|---|---|---|
| 1A | transaction-form: `max` on initial paid amount | Done, set by JS (transaction-form.html:475) |
| 1A | `minlength` on shippingAddress, dispatchFrom | Done on new form, value 5 (:258, :276); not on transaction-edit-form (:234, :245) |
| Audit | transaction-payment-form: `max` on paymentAmount | Not done (transaction-payment-form.html:134-135) |
| 1B | party name `minlength="2"`, phone `minlength="10"` | Done (party-form.html:31, :71) |
| 1C | product name `minlength="2"` | Done (product-form.html:37) |
| 1D | account name `minlength="2"` | Done (account-form.html:64) |
| 1E | cash description min 3 / max 500; amount `min` > 0 | Done (cash-payment-form.html:119, :94; `min="1"`, not 0.01) |
| 1F | expense description min 3 / max 500 | Done (expense-form.html:74) |
| 1G | firm phone `pattern` | Done, Indian mobile pattern (firm-settings-form.html:114) |
| 1H | filter forms | No change needed |

### Phase 2: Backend Validation Strengthening

| Task | Item | Status |
|---|---|---|
| 2A | `validatePhone` | Partly: defined (util/InputValidator.groovy:304), no caller |
| 2A | `validateDescription` 3-500 | Done (InputValidator.groovy:318) |
| 2A | `validateStringMinLength` | Partly: defined (:289), no caller |
| 2A | `validateAccountName`, `validateProductName` | Not added; covered by `@Size` (Account.groovy:31, Product.groovy:29) |
| 2B | cash payment required / max 500 / amount > 0 | Done (CashPaymentController.groovy:78-82; service/CashPaymentService.groovy:82) |
| 2C | expense description length | Done (service/ExpenseService.groovy:60; Expense.groovy:38) |
| 2D | firm settings phone validation | Not done (SettingsController.groovy:62, length 20 only) |
| 2E | party phone validation | Not done (no `validatePhone` call; Party.groovy:33) |

---

## ERROR DISPLAY PATTERN (Minimal)

**Frontend:**
- HTML5 validation auto-displays in browser (no JS needed)
- Example: `<input required>` → browser shows tooltip

**Backend:**
- `ValidationException` is caught by `GlobalExceptionHandler`, which redirects with a flash `error`
  message (controller/GlobalExceptionHandler.groovy:21-26)
- Forms bound with `@Valid` can show field errors: `th:errors` (e.g. account-form.html:53)

---

## CONSISTENCY CHECKLIST (target rules)

| Fields | Rule | Status |
|---|---|---|
| Numeric | `type="number" step="0.01" min required`; backend amount/quantity/rate checks | Partly: `max` missing on paymentAmount |
| Strings with length limits | `maxlength` (+ `minlength`); backend length check | Partly: e.g. cash remarks (cash-payment-form.html:127) |
| Phone, IFSC, GSTIN, pincode | `pattern` + backend check | Partly: GSTIN and IFSC checked in backend, phone not |
| Dates | `type="date" max="today"`; backend rejects future | Done for expense (above) and cash payment (cash-payment-form.html:100-102, CashPaymentController.groovy:81); other date fields not audited |
| Required | `required` + backend check | Not fully audited |

---

## AGENT TASKS

| Agent | Task | Priority | Status |
|---|---|---|---|
| Backend Validator | InputValidator.groovy validators | P1 | Partly (2A) |
| Transaction Form | transaction and payment form sync | P1 | Partly (paymentAmount `max`) |
| Party/Account/Product | party, account, product, firm-settings forms | P2 | Frontend done; phone backend not |
| Cash/Expense | cash-payment and expense forms | P2 | Done except cash description backend minimum |
| Testing | run tests, add tests for new validators | P1 | No test references `InputValidator`, `validatePhone` or `validateDescription` |

---

## Success Criteria (not yet met in full)

- [ ] All tests pass (not run for this check)
- [ ] All numeric fields have min/max/step
- [ ] All string fields have minlength/maxlength
- [ ] All pattern fields have HTML5 pattern + backend regex
- [ ] All required fields have `required` attribute (not fully audited)
- [ ] Backend validators cover all frontend rules
- [ ] No form submits without validation error being caught (not audited)
- [ ] Error messages clear and actionable (not audited)
