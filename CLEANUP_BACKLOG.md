# Cleanup Backlog

Architectural improvements deferred during clean code refactoring (commit 10812ef).
Intentionally skipped per YAGNI principle — add when they show up in profiler/bisects/maintenance.

## High Priority

### 1. Circular Dependency: AdvanceService ↔ PaymentService
**Status:** Triaged with @Lazy (not a fix)  
**Location:** 
- `src/main/groovy/com/trading/app/service/AdvanceService.groovy` line 32
- `src/main/groovy/com/trading/app/service/PaymentService.groovy`

**Problem:**
```groovy
// Current workaround
@Lazy PaymentService paymentService
```
This masks a cyclic concern that should live in a third class (e.g., AdvancePaymentService or AdvanceReconciliationService).

**Why Deferred:**
- Cycle is now at the service layer (not entity/repository layer)
- No performance impact (lazy-loaded correctly)
- Root-cause untangling would require creating new service abstraction
- Acceptable to defer until maintenance burden increases

**When to Revisit:**
- When AdvanceService or PaymentService methods become frequently called together
- When circular call pattern appears in profiler/logs
- As part of a larger payment-flow refactoring

---

## Low Priority

### 2. Inr.fmt() Abstraction Levels
**Status:** Single call site, YAGNI applied  
**Location:** `src/main/groovy/com/trading/app/util/Inr.groovy` line 23

**Problem:**
```groovy
// Mixes 4 levels: sign extraction + decimal split + grouping + concatenation
def fmt(BigDecimal num) {
  def sign = num >= 0 ? "" : "-"
  def absNum = num.abs().toPlainString()
  def parts = absNum.split("\\.")
  // ... grouping logic
  return "$sign${groupedInt}.$decimal"
}
```

**Improvement:**
Extract `groupIndian(String intPart)` helper for reusability and readability.

**Why Deferred:**
- Single call site (no benefit to extraction yet)
- Extract when a second use site appears
- Code is well-commented; functional clarity sufficient for now

**When to Revisit:**
- When second currency formatter (Euro, GBP, etc.) is needed
- When business logic for grouping becomes more complex
- During internationalization (i18n) refactoring

---

## Summary

| Item | Type | Severity | Effort | Trigger |
|------|------|----------|--------|---------|
| @Lazy cycle | Architectural | Medium | High | Performance issue or maintenance pain |
| groupIndian extraction | Code Quality | Low | Low | Second use site |

**Total Code Quality Impact:** Minimal. Both items have acceptable workarounds in place.

