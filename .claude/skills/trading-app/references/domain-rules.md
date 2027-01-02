# Business rules (Indian trading firm) — checked against code 2026-12-24
Code wins over this file; if they differ, fix this file. Paths under `src/main/groovy/com/trading/app/`.
When unsure about Indian GST / commerce meaning, ask the owner instead of guessing.

## GST
- GST **rate** belongs only to `Product.gstRate` (HSN slab 0/5/12/18/28; default 0 = no GST). No rate fallback from party or firm.
- Single-line GST amount is set in one place, `Transaction.applyProductGst()` (rate × (qty×rate − discount), 2 dp), called at create (controller, service, bill import) and on edit only when qty/rate/discount/product change. Stored in `Transaction.gstAmount`; `amount` includes it. Journal posts it to GST Output/Input; the invoice prints the stored figure (CGST = tax/2 rounded, SGST = rest). Forms show it read-only (JS mirror). 2026-12-25
- Firm and party carry a GST **number** (GSTIN, 15 chars), `FirmSettings.gstNumber`, `Party.gstNumber`; validated and uppercased by `InputValidator.validateGstin`.
- `InvoiceLineItem.gstRate` is copied from the product when the line is made (later product edits don't change old invoices).
- Party category INDIVIDUAL = B2C (GSTIN optional, address shown), BUSINESS = B2B (GSTIN required). Line items carry CGST+SGST or IGST (`InvoiceLineItem.igstPercent` etc.).
- Tax invoices only for SALE. e-Invoice eligibility depends on the firm's annual turnover, not one transaction's amount (logic lives on the `Transaction` entity).
- HSN/SAC code of a product: 4, 6 or 8 digits, refused otherwise (`InputValidator.validateProduct`). The official list (GST portal, file of 1 Jan 2027) is inside the app; a code that is not in it is told, not refused. The list has no GST rate, so nothing is filled in from it. Shop words (atta, dal, haldi) are turned into the words of the list in `HsnList.ALSO`; they only help to find a code, the owner picks it. When no code has all the words, the one named last counts most ("Cattle Feed" is feed); colours are left out, and so is the pack ("Wheat Bag") unless the list has it with the rest ("Paper Bag").

## Advances and opening balance
- `Party.advanceReceived` (they paid us ahead, ≥0) and `Party.advanceGiven` (we paid them ahead, ≥0). `getAdvanceBalance()` = received − given (transient, for old readers). The old signed `advanceBalance` field is gone.
- Cash payment (`CashPaymentService` ~L123): RECEIVED → `recordReceived`; PAID while `advanceReceived > 0` → `refundReceived` (repaying their advance); other PAID → `recordGiven`.
- Usable advance (`AdvanceBalanceCalculator.calculateUsableAdvance`): SALE uses `advanceReceived`, PURCHASE uses `advanceGiven`. On a given day only what was there from that day on counts (`usableOn`, lowest running balance; `AdvanceService.requireAdvanceOn`), also when the bill is moved to an earlier day.
- Party ledger shows `advanceRemaining = |received − given|`, colour by sign (`PartyBalanceService.getPartyLedger`).
- Advance can be applied at transaction create (`useAdvance`/`advanceAmount` → `TransactionService.createTransaction` → `AdvanceService.applyAdvanceToTransaction`) or later via POST `/transactions/{id}/add-payment` (`useAdvancePayment`/`advanceAmountPayment`).
- Opening balance: `Party.openingBalance` is saved as 0; the amount and direction live in a `CashPayment` with `paymentMode=OPENING` (form: RECEIVED = "we owe them", PAID = "they owe us"). Contra is Opening Balance Equity both ways. Owner decision: not editable after creation.
- One running balance per party (2026-12-25): a cash RECEIVED first settles `advanceGiven`, the rest raises `advanceReceived`; a PAID first refunds `advanceReceived`, the rest raises `advanceGiven` (`CashPaymentService.createCashPaymentWithAdvanceUpdate`). Journal account per side: `PartyLedgerAccountService.advanceBalanceAccount` — BUYER's dues and SUPPLIER's payable in the party's own ledger; true advances (BUYER/BOTH received, SUPPLIER/BOTH given) in Customer/Supplier Advances. Party type cannot change once it has any transaction or cash payment.
- Settle-first invariant on `Party.advanceReceived`/`advanceGiven`: at most one is non-zero at rest. Primitives on `AdvanceBalanceCalculator` (`recordReceived`/`recordGiven`/`reverseConsumption`) do not enforce it; the invariant is held by `CashPaymentService.createCashPaymentWithAdvanceUpdate` which splits each incoming amount into `settled` + `fresh` before calling the primitives. If a new caller breaks it, `AdvanceBalanceCalculator.refreshFromEvents` heals the cache on the next cash-payment delete (`CashPaymentService.deleteCashPayment` → `refreshPartyAdvanceCache`).
- Open: a cash receipt does not settle open invoice dues (it becomes an advance to apply by hand); BOTH party's opening dues sit in Supplier Advances.
- Party ledger rows are classified by a structural `entryKind`, never by matching description text (old "cash"/"Cashew" false match).

## Payments and locking
- `Transaction.paidAmount` and `dueAmount` are `@Formula` sums over `payment_history` (only `@Formula` fields in the app).
- Later payment on an invoice carries a user-chosen date (`PaymentService.validatePaymentDate`): not future, not before the invoice, not in a closed FY. A closed-year invoice can be paid in an open year. Delete locks by the payment's own date FY. Initial payment is dated with the invoice.
- Before changing a party's balance, lock it: `PartyRepository.findByIdForUpdate` (PESSIMISTIC_WRITE). Used in AdvanceService, PaymentService, TransactionService, PartyReconciliationService, PartyBalanceService, PartyService. `CashPaymentService` gets the party from its caller.
- Transaction type (SALE/PURCHASE) and party cannot change on edit (owner: expected).
- Only one CASH account is allowed (owner: intentional). Payments, expenses etc. cannot be booked against a LIABILITY (loan) account; money to/from a loan goes through Loan received / Loan paid back (`LoanService`).
- How it was paid decides the account, on party payments and on payments added to a saved bill (money typed while entering a bill goes to the picked account but is labelled CASH, NEW57): CASH → the cash account, ONLINE / BANK_TRANSFER / CHEQUE → a bank account; the form preselects the default bank of Settings, Your firm.

## Financial year
- FY is fixed 1 April – 31 March (`util/FinancialYears`; settings field is read-only text). `FirmSettings.financialYearStart` is informational only.
- Close: Settings page → "Close Financial Year" → POST `/settings/close-fy` → `FinancialYearService.closeFinancialYear` (FIRM user only; label must be a real FY like 2024-25; only after the FY end, which follows the firm's FY start). Batch `@Modifying` updates set `closedAt` on transactions, expenses, income, then closing journals move P&L and Drawings into Capital A/c (proprietorship; Retained Earnings unused). P&L reports exclude `fyClose:` vouchers, so a closed year still shows its figures; balance sheet adds profit of earlier unclosed years. Closed rows are read-only (`isEditable`). Irreversible.
- `getClosedFinancialYears` is cached per firm (key = TenantContext user id); evicted after commit of a close. `getClosableFinancialYears` lists ended, unclosed years with data.
- Credit / debit notes exist (`CreditDebitNoteService`): lower the party's due, sales/purchases and their share of the GST, never more than the bill; a returned quantity moves stock. Notes that add up to the bill undo it to the paisa. The time limit of sec. 34 (30 November) is not enforced.
- Round-off (`Transaction.roundOff`): a SALE is saved in whole rupees, a PURCHASE and an imported bill keep their paise (`keepPaise`). Sales from before V12 have it empty, print rounded as they always did and keep their paise until their amount is edited.
- Cancelled bill (`Transaction.cancelledAt`): amount, GST and round-off 0, number kept, read-only, left out of stock, reports and the import's duplicate check.

## Invoice numbers
- `InvoiceSequenceService.nextForFinancialYear` uses a persistent `InvoiceCounter` per firm + FY. Owner decision: never reuse a number after delete; gaps are fine.
- The number shown and printed is `Transaction.getBillNumber()`: the typed one, else FY/sequence for a sale, none for a purchase without the supplier's number. A sale number typed on the form is refused (import: same party refused, other party only a warning) when a live sale of that year has it or when it looks like FY/sequence (`TransactionValidator.validateSaleNumber`, not for imports).
- An imported bill with several products is one row per product; only the first row holds the PDF, the others find it by party, type, number, year and customer (`DocumentService.getBillToShow`).

## Bill import (PDF → draft → review → commit)
- Needs the firm's GSTIN under Settings, Your firm (else `IllegalStateException`).
- Direction (`BillTextParser.detectDirection`): our GSTIN absent → reject; only our GSTIN → SALE (B2C); ours before the other GSTIN → SALE (we are seller, top of bill); after → PURCHASE; positions unclear → SALE.
- Firm-name check (`BillImportService.validateFirmName`): name on the line above our GSTIN, fuzzy match to `FirmSettings.firmName` (`normalizeName`: Shree↔Shri, Pvt Ltd↔Private Limited; `levenshteinDistance` ≤ max(2, 5% of shorter)). Result MATCH / MISMATCH / NOT_FOUND is a warning only; save is allowed.
- Party name side: the fuzzy check only confirms which side is ours; the other GSTIN's block is the party.
- Reading: `BillRows` (words with their place, every page) → `BillTable` (heading → what each column holds) → `BillLineItems` (quantity × rate ÷ per − discount = amount decides; the heading, units and order only choose when several fit). Rows about payments and totals, and everything below the grand total, become a note, never a line; a serial number that is missing is told. What the bill leaves open (quantity or rate, which unit) is asked on the page (`LineDraft.ask`). Page 2 counts only when its serial numbers go on, or page 1 has no total and page 2 no other invoice number. Owner: when in doubt ask, never guess.
- Product of a line (`matchProducts`): chosen without asking only when a single product can be meant (`BillNameMatcher.sameProduct`): the same words, or all words of one name in the other and HSN codes that agree (no code on one side: only suggested). Codes have 4, 6 or 8 digits (`sameHsn`): 1507 and 15079010 agree, 15071000 and 15079010 cannot be told, 1507 and 1514 differ. One code covers many goods, so it never chooses alone. Another pack size is only suggested.
- Commit (`BillCommitService`): all ticked lines or nothing; a line whose quantity × rate is more than ₹1 off the printed amount before GST is refused unless "These figures are right" is ticked, whatever was typed. GST is the product's rate; the printed rate is only compared. The payment goes over the ticked lines from the top, each in full before the next, never more than they come to; it is only what the user types, the PDF's own payment rows are ignored. The PDF goes with the first ticked line. A quantity in another unit than the product's is refused unless ticked as right (the form says which unit its figures are in; the page turns MT into KG by itself). A rate with more than 2 decimals is rounded up and the difference goes off as discount. The same number, party and direction in the same financial year is refused, whatever was read. Amount from before of a new party: a customer owes it, a supplier is owed it, dated with the bill.
- Quantity, rate and discount have at most 2 decimals everywhere (`InputValidator.validateTwoDecimals`).

## Bank statement check
- One line of the bank is one entry of that bank account in the journal: same amount, same direction, at most 3 days apart; the same day goes first. Then all entries of one party on one day together (one payment for several bills). Later than that (a cheque), or several entries of other days or parties, is only offered, up to 90 days. Found pairs are worked out at every look, never stored; a corrected voucher counts on the day of its record.
- A file without signs or Dr/Cr leaves the direction open; then the amount alone decides. Days stand before months (30/04/2026); a file with the month first is refused, a row with more cells than the heading (or than most rows) is left out and told. Entries on days between two files more than a week apart are only counted.

## Depreciation
- Cost × rate / 12 a month, full month for the month of purchase, posted by hand with one button: every missing month of an open year, dated at its end; the present month is dated today. If the accountant books it elsewhere, the button must not be used as well.

## Validation
- Backend `InputValidator` is the source of truth; forms mirror it with plain HTML5 attributes (required, min, max, pattern, minlength, maxlength, step) — no heavy JS. Plan: `docs/VALIDATION_MASTER_PLAN.md`.
- Phone: exactly 10 digits starting 6-9, optional `+91` with space/dash: `^(\+91[\s\-]?)?[6-9]\d{9}$` (InputValidator, party-form, firm-settings-form).
- Description fields 3-500 chars (`validateDescription`).

## Firm settings / dashboard
- `FirmSettingsService.getSettings` returns an unsaved default when no row exists. Dashboard banner "complete firm settings" shows only while `firmSettings.id == null`; saving once (even with GST blank) dismisses it. Don't key it on GST being filled.
- Bank fields (`bankName`, `accountNumber`, `ifscCode`, `bankBranch`) are nulled for CASH accounts, blanks → null (`AccountService.normalizeBankFields`).

## UI conventions
- One name per thing on screens: Sale, Purchase, Bill (not transaction); Receive money, Pay money; You will receive, You have to pay; Full account (not ledger); Machines and vehicles (not assets); Returns (credit and debit notes); Save on every form. The books and CSV keep the Tally names.
- Pages use `th:replace="~{layout :: html(title=..., content=~{::.content})}"`: a page's own `<head>` is discarded. Put assets in `layout.html` or inside `.content`; prefer native inputs (`<input type="date">`). `invoice.html`, `login.html` don't use the layout.
- Pincode autocomplete is inline in `layout.html` (loads `/static/pincodes.json`, falls back to api.postalpincode.in for unknown 6-digit pins); bind with `[data-pincode]` inside `[data-address-block]`.
- Owner prefers root-cause fixes over hiding symptoms (e.g. real `/.well-known/**` mapping, not log suppression).
