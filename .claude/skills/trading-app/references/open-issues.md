# Open issues (one-liner per row; refresh before acting)
Paths: `src/main/groovy/com/trading/app/` and `src/main/resources/templates/`. Status: OPEN / PARTIAL / DONE / WONTFIX.
Owner rule (2026-12-30): one line per row, no per-fix notes.

## OPEN / PARTIAL (2027-01-02; same ids and order as `docs/issues/index.html`, change both together)
| ID | What | Where |
|---|---|---|
| NEW25 | ACCOUNTANT: GST share on credit/debit notes; a note after 30 November (sec. 34) is saved with a warning, not refused (CN-21); the last note carries any GST-rate correction made between notes | CreditDebitNoteService |
| NEW26 | ACCOUNTANT: GST Input under "Duties & Taxes", "Round Off" ledger, invoice copy labels | util/LedgerGroup, invoice template |
| NEW41 | OWNER: scanned or photographed bills are not read, and the QR code of an e-invoice is not used; both need a new library (QR via ZXing approved 2027-01-02, needs a sample signed e-invoice PDF; OCR still open) | BillImportService |
| NEW43 | Import: of a product name over two rows only the row with the figures is taken (needs a sample bill; owner has none) | BillLineItems |
| NEW50 | PARTIAL: bank statement check, rare — a file without a balance column in which most rows have a comma in the text is read one column off (needs the failing sample CSV); the two page messages are now shown | BankStatementParser.parse |

## Fixed (recent)
| ID | What | Commit |
|---|---|---|
| NEW43 (Hindi heading) | A goods table headed in Hindi (क्रम/विवरण/एचएसएन/मात्रा/दर/राशि...) is recognised and read; ROLES + headingWords + HINDI word set in BillTable, additive so English is unchanged (BillTableHindiTest) | after b9e1b68 |
| NEW39 | Backups stream to a temp file on disk instead of being built whole in RAM; scheduler moves it, downloads stream it (zipDirectoryToFile) | after 7f808bc |
| NEW50 (messages) | Reconciliation page names the between-files entries (4ab7b12) and now says only the first 200 open lines get entries to pick | after 7f808bc |
| NEW57 | First payment on a bill takes its mode from the account (bank = transfer, not cash); dead mode-keyed getters made mode-independent | after f367614 |
| NEW58 | A sale with no number prints a stable {FY}/{id}, not the running count of all bills | after f367614 |
| NEW59 | Typed sale-number check runs inside the firm-row lock, so two saves at once cannot both pass | after f367614 |
| NEW60 | Home overdue count nets the party's advance before counting a bill overdue | after f367614 |
| NEW61 | Reconciliation adjustment takes its payment mode from the chosen account | after f367614 |
| NEW62 | Bill vouchers carry the bill number (typed or the app's own); COGS narration shows it, not #id | after f367614 |
| NEW65 | An unknown address shows a "Page not found" page, not an empty 404 | after f367614 |
| NEW66 | A client that disconnects mid-send is logged quietly; no error page is written over a started response | after f367614 |
| NEW47 | HSN search knows poha, kurti/kurta, zip/zipper, kettle (ALSO) | after f367614 |
| I-01 to I-06, I-14 | Menu of 8 places with the pages of the open one below it, "New" on every page, one name per thing, next step after saving (ideas of docs/improvements) | after 5886821 |
| NEW64 | The menu did not open on a phone: `.sidebar { display: none }` also hid the drawer | after 5886821 |
| NEW51 | UPI, transfer and cheque need a bank account, cash the cash account; the form preselects account and direction (CP-15) | 5886821 |
| NEW52 | One bill number on list, bill, print, search and CSV (Transaction.getBillNumber); the sale form refuses a number another sale of the year has, the import only warns when it is another customer (TX-25) | 5886821 |
| NEW53 | Every row of an imported bill opens its one PDF (BI-19) | 5886821 |
| NEW54 | One party total everywhere, worked out without writing when Home, Parties, search or ledger is opened (PA-15) | 5886821 |
| NEW55 | Font, icons and Bootstrap script are served from static/vendor; no page loads them from the internet (RP-15) | 5886821 |
| NEW56 | Bill list fits 1366 px, print button after saving, opening rows, expense date, party kind, type on Add Payment, walk-in switch without circles (RP-15) | 5886821 |
| NEW63 | The page of a bill with an attached file broke off in the middle and could not be saved: the file size used a class Thymeleaf refuses | 5886821 |
| NEW48 | Bank statement check: every line is compared with all entries of that bank account, and both sides show what the other lacks (BR-01 to BR-10) | 4ab7b12 |
| NEW49 | Depreciation: a button on /assets posts this month and every missing one of an open year, never more than the cost (AS-05, AS-09) | 4ab7b12 |
| NEW43 | Import: a goods line that was not read can be added on the page (BI-18) | 4ab7b12 |
| NEW46 | "7 Up" as the first product of a bill without a serial column is read (BillLayoutsTest) | 4ab7b12 |
| NEW40 | The backup pages tell how many attached files are gone from the disk (BackupFaultsTest) | 4ab7b12 |
| NEW45 | The official HSN/SAC list is in the app: the HSN field of a product searches it by code or words, and a code has 4, 6 or 8 digits (PR-11, HsnListTest) | a1becea, 56ed7a1 |
| NEW44 | Bill import: long units below the quantity, "Qty. + Free" headings and "10 + 2" are read, KM-77 and km-77 are one bill (BillLayoutsTest, BI-14) | a1becea, 56ed7a1 |
| NEW42 | Bills of most layouts are read by the place of the words, all pages, with unit, discount and rate per 10 KG; the product is found by its name and can be searched (BillLayoutsTest, BI-15 to BI-17) | ec3fd2a |
| NEW38 | The payment typed at import goes over the ticked lines from the top; rows about payments and totals are never goods (BI-13 to BI-15) | ec3fd2a |
| NEW35 | The bill edit page warns when the GST of the bill is not the product's rate of today; owner's decision 2027-01-02: GST stays from the product (TE-25) | ec3fd2a |
| NEW31 | Import of a bill saves all ticked lines or none, asks when quantity x rate does not match, takes the corrected figures and books the amount of a new customer on the right side; the page's script loads again (BI-01 to BI-12) | e82f648 |
| NEW32 | Automatic backup can be switched on (V15); full and firm backups restore, are tried out before anything changes, and the full one holds the attached files (BackupFaultsTest) | e82f648 |
| NEW33 | Switched-off staff are signed out at once, ticked rights work, no role comes in with a firm backup, a switched-off firm can be switched on (StaffAccessTest) | e82f648 |
| NEW34 | An advance cannot be used on a bill dated before it came (CP-13, CP-14) | e82f648 |
| NEW36 | First credit/debit note of a second year was refused: number was unique per firm, not per year; V14 (CN-22) | dfb8dcd |
| NEW37 | A fully paid bill that got a note afterwards could not be edited (CN-23) | dfb8dcd |
| NEW30 | "Saved" message was shown twice on /admin/firms, its users page and /firm/users; layout.html alone shows messages (RP-01 counts them) | 5023717 |
| NEW22 | Backups of schema version 9 or older restore: firms are made from the owners' logins; one firm's backup keeps the logins and rights that are there (SC-20) | d265db8 |
| NEW24 | A bill entered after a year was closed never comes before a sale of that year, whatever its date (FY-11, FY-17) | d265db8 |
| NEW28 | New-bill form ignores a late stock reply of the product or type picked before | d265db8 |
| NEW27 | Unused ReportService.getFinancialSummaryData and its helpers deleted | d265db8 |
| NEW7 | Every Groovy file under 500 lines: BillVoucherService, FirmBackupBundle, FullBackupBundle, BillLineItems, AmountInWords split off | d265db8 |
| NEW29 | Adding staff or restoring was refused when no login had the firm's number (V10 left two links on app_user); V13 drops them | d265db8 |
| NEW9 | Credit/debit note takes back its share of GST and round-off; returned quantity moves stock (sec. 34 limit of 30 November is not enforced) | 0deff48 |
| NEW10 | "Cancel this bill": keeps the number, entries reversed on the bill's date; refused with a payment, a note or a closed year | 0deff48 |
| NEW11 | Decided: bills and machines keep correcting on their own date; loan entries do too | n/a |
| NEW12 | GST Input under "Duties & Taxes", shown net with GST Output on the balance sheet | 0deff48 |
| NEW13 | Buttons a viewer/editor may not use are hidden; closed-year buttons stay and refuse | 0deff48 |
| NEW14 | Sale is saved in whole rupees, paise go to "Round Off"; imported bills and bills from before V12 (round_off empty) keep their paise until edited | 0deff48 |
| NEW15 | New account's opening balance is dated 1 April of the running year | 0deff48 |
| NEW16 | Loan receipt and repayment can be corrected and deleted (LoanService; list on /accounts) | 0deff48 |
| NEW18 | First two bills of a year saved at once both get a number (firm row locked) | 0deff48 |
| NEW19 | V12 empties stock values, startup (and a restore) works them out for every product | 0deff48 |
| NEW21 | Invoice copies: recipient, transporter, supplier | 0deff48 |
| NEW23 | Every year before a closed one is locked too | 0deff48 |
| FORM-CHECK | The check before saving a new bill was outside the served fragment and never ran; now it does (RP-01 guards every page) | 0deff48 |
| NEW17 | Unused code deleted (owner-approved 2027-01-01): BulkImportService, ImportValidationService, TransactionService.reimportTransactionFields, AccountingReportService (+ its test), JournalPaymentReplayService | 2f2191c |
| E2E | 39 faults found by the 211-case dry run, listed with their cases in `docs/testing/index.html` | 71c955d |
| VIEW | Owner words by default, one profit figure on every page, Tally groups and CSV on demand for balance sheet, P&L, trial balance, day book, account ledger | 71c955d |
| AC | Multi-user per firm: FIRM_VIEWER/EDITOR sub-users, capabilities (CAN_EXPORT/BACKUP_RESTORE/IMPORT_BILL/MANAGE_USERS), audit, @EnableMethodSecurity (was off); FIRM→FIRM_ADMIN migration | a751084, 7a66afc |
| AC-1 | @PreAuthorize FIRM_EDITOR on all firm-data create/edit POSTs (party/product/transaction/income/expense/account/transfer/asset/document/loan/CN-DN/reconciliation); FIRM_ADMIN on account-deactivate, settings-save, FY-close | 83a09a5 |
| AC-2 | Firm backup/restore now includes APP_USER sub-users, USER_CAPABILITY and PERMISSION_AUDIT (owner-id rewritten on import, FKs remapped via APP_USER remap seeded with sourceOwner→target) | d6546c5 |
| NEW4 | Asset edit pre-fills Acquired on (ISO) | ad60b57 |
| NEW5 | Firm import remaps FIRM_SETTINGS.DEFAULT_BANK_ACCOUNT_ID | ad60b57 |
| G40 (line GST) | InvoiceLineItem uses GstCalculator.calculateGstAmount | ad60b57 |
| NEW-E | TB/BS no longer drop inactive accounts with history | a7e5290, ad59097 |
| NEW-M | Destructive delete endpoints flipped GET→POST (expenses, income, products, delete-payment) | a7e5290 |
| NEW-O | PartyController ModelAttribute consistent as `party` | a7e5290 |
| NEW-I (perf) | Party-ledger lookup uses indexed `findFirstByPartyId` | a7e5290 |
| NEW-I (race) | Flyway V2 adds unique index `ux_account_owner_party` on (owner_user_id, party_id) | f368f46 |
| NEW-A | AccountTransfer accepts `transferDate` param; FY-closed refused | f368f46 |
| NEW-B | AccountService.postOpeningCapitalJournal accepts `openingDate`; default = firm FY start | f368f46, ba5f609 |
| NEW-C | Loan EMI accepts `paymentDate`; deterministic sourceRef; duplicate detection | f368f46 |
| NEW-D | Asset dispose refuses closed FY | f368f46 |
| NEW-F | GST: inter-state supply = IGST (B2B or B2C), intra-state = CGST+SGST | f368f46 |
| NEW-R | Unused `application-prod.properties` deleted | f368f46, 974e3ba |
| F1/F2/F3/F4/F5/F6/F7/F8/A1/A2/A6/G35/G41/JM6/JM49/JM60/SG60/SG62/SG64/OI36/OI37/OI38/OI39/OI43/OI44/NEW1/NEW2/NEW3/#04/#05/#07/#10 leak | see git log | 04785c8, 48a6e3a, 6f25d02, c9b196a, 5e2d2a0, 5828391, 22915ea |
| DASH-OOM | Dashboard `/`: `countOverdueParties` no longer calls getTopDebtors(Integer.MAX_VALUE); OOM fixed | b1726c7 |
| LIMIT-CAP | PartyRankingService top-N capped at 1000 by construction | 4bb09fd |
| FORM-6 | 6 misleading form fields (payment-type disabled-select, truthful transactionDate, product rate hint, FY dummy input, stateCode always visible) | fb43b23 |
| CAT-DROP | Account-form Category dropdown dropped; server derives from type | e0eec08 |
| JS-3 | 3 pre-existing JS bugs (delete-user confirm, firm-settings state-code toggle, payment-form onsubmit stray `}`) | 9e463c3 |
| NEW8 | Flyway 9.22.3 → 10.22.0 (H2 2.x compatible); baseline 214/0/4/2 preserved | f1c8038 |
| L46g | Transaction create form already had transactionDate field (stale) | n/a |
| NEW-Q | 4 single-use exceptions collapsed to ValidationException (AdvanceBalance/BusinessRuleViolation/InvalidProduct/Reconciliation deleted) | 90f5a02 |
| #09 | Deactivate confirm text now honest ("Only works if no payments…reference it; otherwise refused") | b2643d0 |
| #08b | `createAdjustmentEntry` + its test deleted (no production caller, posted no journal) | 2fb1f6a |
| OI46 (unused) | validatePhone + validateStringMinLength deleted (no callers) | b2643d0 |
| OI46 (cap) | InputValidator.validateAmount rejects > ₹1,00,00,000 (sanity cap, owner-approved); cash-payment form also carries max="10000000" | eebeb35 |
| F8b | AssetService.update refuses when either the current or new acquiredOn sits in a closed FY | 31a9b65 |
| #15 | TransactionStatus column + enum + guard + test dropped; Flyway V5 alter table drops column | 6846a79 |
| L46d | BulkImport UPDATE now routes through new TransactionService.reimportTransactionFields which re-posts the journal | 75e11f9 |
| NEW-H | postClosingJournals now also closes Opening Balance Equity → Capital A/c (idempotent, keyed on fyOpeningEquity:<fy>) | a0b04ec |
| #15 fix | SearchService/TransactionExportService stopped reading `t.status` after column drop (verifier catch) | 03750c4 |
| F1b | TenantAwareRepository now overrides getReferenceById/getOne/getById to route through tenant-checked findById | 4f15a73 |
| SG67 | Firm backup ZIP now carries attachments/<docId>/<basename>; restore side copies files back and updates STORAGE_PATH | 6e4bf20 |
| SG65 | Bill-import commit creates one Transaction per draft.lines entry (shared party/invoice/date, line's own product/qty/rate); unmatched lines reported in flash | 8d1def1 |
| JM1/A3 | STOCK-purchase inventoryIn journal now uses net taxable (qty×rate − discount, excl. GST) via taxableValueForStock helper; also handles multi-line bills | 47f430c |
| #10 | Backup schedule UI (frequency / retention / folder) + "Backup now" + last-auto-backup readout added to data-admin | 9a3efbd |
| A4 / NEW-A / NEW-J / NEW-K (part 1) | ExpenseService/IncomeService delete now posts a today-dated reversal via JournalService.reverseBySourceRef; original entries preserved for audit | fb99991 |
| L46c | Credit/Debit Notes: V6 migration + entity + service + controller + templates; separate CN-/DN- numbering per FY, originalTransactionId FK, 2-line journal, closed-FY lock | 996aeb8 |
| NEW-L | Party/Product/Asset/Income controllers whitelist bindable fields via @InitBinder.setAllowedFields; mass-assignment surface closed | 309a2eb |
| NEW-P | ReportService.getDailyLedger now emits a journal: block (revenue, gross profit, income/expense/net profit) sourced from LedgerReportService.getProfitAndLoss; dashboard + daily-ledger render it | 7859bd4 |
| NEW7 (part 1) | BillNameMatcher extracted from BillTextParser (normalizeName, levenshteinDistance, fuzzyNameMatch); parser 590 → 547 lines | 4b0d298 |
| A4 / NEW-A / NEW-J (part 2) | AccountTransferService.deleteTransfer + CashPaymentService.deleteCashPayment post today-dated journal reversal via reverseBySourceRef; buttons on /accounts and /cash-payments | 1aa5652 |
| NEW-K | ExpenseService.updateExpense / IncomeService.updateIncome reverse the old journal and re-post a fresh entry; forms + list edit buttons wired; reverseBySourceRef now per-original-entry idempotent | 206e527 |
| NEW7 (part 2) | TransactionQueryService extracted — 5 read methods + decoratePrimaryBillFlag; TransactionService 703 → 666, delegators preserve the public API | 038bf88 |
| NEW7 (part 3) | DataPortabilityTenantTables extracted (TENANT_TABLES, SOURCE_REF_TABLES, remapSourceRef); DataPortabilityService 836 → 803 | 6d99704 |
| NEW-J follow-up | Cash-payment delete now resyncs Party.advanceReceived/Given cache via AdvanceBalanceCalculator.refreshFromEvents (signed net over cashPayments + ADVANCE paymentHistory rows); no more drift | 018e82e |
| First-login admin pwd | Seeded admin forced to change one-time gibberish password on first login: User.mustChangePassword flag (V7), StartupSeed sets it when password was generated, MustChangePasswordInterceptor redirects to /admin/users/{id}/change-password, UserService.updatePassword clears it, template banner | 15b0f43 |
| G40 | Active-cash helper deduped in AccountService (06a74e6); remaining cross-service `findFirstByPartyId` is a one-liner, no wrapper warranted | n/a |
| G40-JS | Dead unrendered JS removed from transaction-edit-form (06a74e6); create/edit validators are not mechanical duplicates (different UX, error-list vs alert) | n/a |
| NEW6 / JM58 / JM59 | JournalBackfillService deleted (owner-approved: too error-prone to trust); reconciliation report kept as read-only diagnostic | pending |
| OI42 | `AtomicDualWriteAuditTest` + `testCreateTransactionWithInitialPaymentAtCreation` deleted (owner rule: keep tests minimum, drop broken/incomplete) — baseline 209/0/0/2 | pending |

## WONTFIX (owner)
· NEW20 (2027-01-02: a human code review before production is accepted as-is — personal project, owner reviews himself; the two 2027-01-02 reviews already fixed NEW31-NEW34)
#06 one active cash account · #11 edit can't change party/type · #13 no such issue · JM4 opening-balance-as-advance · L46f (B2B block, CGST/SGST/IGST ledgers, intra-state e-way bill; round-off was taken up as NEW14)
· L46a / L46b / L46e (2026-12-30: current always-to-advance routing matches firm's intent)
· A5 / NEW-G (2026-12-30: no GST tracked on expenses, no remittance flow)
· NEW43 cess (2027-01-02: firm trades no cess-notified goods — pan masala, tobacco, aerated drinks, coal, motor vehicles; compensation cess not tracked, like GST-on-expenses)
· CGST/SGST/IGST ledgers = L46f WONTFIX, but note: the tax invoice DOES show the split (derived at view time in TransactionController.viewInvoice — intra: GST/2 each; inter: all IGST); only the journal keeps one combined GST Output/Input ledger
· OI45 (2026-12-30: no monthly depreciation screen; CA lump-sums at FY close; 2027-01-02: one button on `/assets` posts all missing months, NEW49)
· NEW-N (2026-12-30: backup.html vs data-admin.html are different audiences, not a dup)
· G40 / G40-JS (previously stamped stale/re-scoped — 0e2b5bd)

## Owner rules in force
- Fix bugs only on the broken path; existing `./data` not needed; tests are committed (owner, 2027-01-01); Flyway allowed.
- #01 top name on bill is seller; #02 keep last-seq counter, gaps OK; #04 opening balance not editable; #05 any payment mode OK for B2B; #10 every firm gets its own schedule.
- Auth/tenancy/backup changes (F1b, NEW5, #10) flag for human review.
