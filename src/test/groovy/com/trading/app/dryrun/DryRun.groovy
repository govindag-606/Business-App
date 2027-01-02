package com.trading.app.dryrun

import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.*
import com.trading.app.security.TenantContext
import com.trading.app.service.*
import com.trading.app.util.FinancialYears
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

import java.time.LocalDate

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get as httpGet
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post as httpPost

/**
 * Drives the app through its real form URLs, one fresh firm per case, and collects what went wrong.
 * Every action returns [ok: saved?, msg: what the user was told, id: id of the new record].
 */
class DryRun {

    @Autowired MockMvc mvc
    @Autowired UserRepository users
    @Autowired AccountRepository accounts
    @Autowired PartyRepository parties
    @Autowired ProductRepository products
    @Autowired InventoryRepository inventories
    @Autowired TransactionRepository transactions
    @Autowired CashPaymentRepository cashPayments
    @Autowired AccountTransferRepository transfers
    @Autowired ExpenseRepository expenses
    @Autowired IncomeRepository incomes
    @Autowired AssetRepository assets
    @Autowired CreditDebitNoteRepository notes
    @Autowired JournalEntryRepository journal
    @Autowired BankStatementLineRepository statementLines
    @Autowired AccountService accountService
    @Autowired LedgerReportService ledger
    @Autowired StatementService statements
    @Autowired InventoryService inventory
    @Autowired FinancialYearService years
    @Autowired PartyService partyService
    @Autowired PartyReconciliationService reconciliation
    @Autowired DataPortabilityService backup
    @Autowired PlatformTransactionManager txManager
    @Autowired JdbcTemplate jdbc
    @Autowired WebInvocationPrivilegeEvaluator urlRules

    static final List<String> FULL_ACCESS = ['ROLE_FIRM_ADMIN', 'ROLE_FIRM_EDITOR', 'ROLE_FIRM_VIEWER',
                                             'CAP_EXPORT', 'CAP_IMPORT_BILL', 'CAP_BACKUP_RESTORE', 'CAP_MANAGE_USERS']
    static final LocalDate START = LocalDate.of(1900, 1, 1)

    final LocalDate today = LocalDate.now()
    final LocalDate yearStart = FinancialYears.startOf(today)
    final LocalDate lastYear = yearStart.minusDays(60)            // a working day of the previous financial year
    final Map<String, List<String>> results = new LinkedHashMap<>()
    private final String run = UUID.randomUUID().toString()[0..7]
    final Map<String, List<String>> open = new LinkedHashMap<>()
    private List<String> problems = []
    private List<String> tables
    private int seq = 0

    Long firm
    Long cash
    Long bank
    Long loan
    String ownerLogin

    // ── running cases ────────────────────────────────────────────────────────

    /** -Ddry.only=TE-01,PM-08 runs just those cases. */
    static final List<String> ONLY = (System.getProperty('dry.only') ?: '').tokenize(',')
    private static boolean skip(String id) { ONLY && !(id in ONLY) }

    /** One case in its own firm, then all book checks. */
    void check(String id, Closure body) {
        if (skip(id)) return
        problems = []
        attempt { newFirm(); body.call(); verifyBooks() }
        results[id] = problems
    }

    /** Same event recorded two ways (or: corrected later / right first time): the books must be equal. apart = figures that may differ. */
    void same(String id, Closure first, Closure second, boolean byMonth = false, String apart = null) {
        if (skip(id)) return
        problems = []
        Map a = null, b = null
        attempt { newFirm(); first.call();  verifyBooks(); a = picture(byMonth) }
        attempt { newFirm(); second.call(); verifyBooks(); b = picture(byMonth) }
        if (a != null && b != null) {
            (a.keySet() + b.keySet()).findAll { apart == null || !it.startsWith(apart) }.sort().each { k ->
                if (amount(a[k]) != amount(b[k])) problems << ("${k}: ${amount(a[k])} here, ${amount(b[k])} the other way" as String)
            }
        }
        results[id] = problems
    }

    private void attempt(Closure body) {
        try { body.call() } catch (Throwable t) {
            def at = t.stackTrace.find { it.fileName?.endsWith('Cases.groovy') }
            problems << ("crashed: ${t.class.simpleName}: ${t.message?.take(200)} (${at?.fileName}:${at?.lineNumber})" as String)
        }
    }

    void fail(String what) { problems << what }
    void expect(boolean good, String what) { if (!good) problems << what }
    void eq(def expected, def actual, String what) {
        if (amount(expected) != amount(actual)) problems << ("${what}: expected ${amount(expected)}, got ${amount(actual)}" as String)
    }
    /** Must be saved; returns the new id. */
    Long ok(Map r, String what = '') {
        if (!r.ok) problems << ("should be accepted ${what}: ${r.msg}" as String)
        return r.id as Long
    }
    /** A case whose right answer is the owner's choice: reported as an open question, while the book checks still count. */
    void ask(String id, String question, Closure body) {
        if (skip(id)) return
        problems = []
        attempt { newFirm(); body.call() }
        open[id] = problems ? [question] + problems : []
        problems = []
        attempt { verifyBooks() }
        results[id] = problems
    }
    /** Must be refused with a message, leaving every row of the firm exactly as it was. */
    void no(Closure<Map> action, String what) {
        Map before = rows()
        Map r = action.call()
        if (r.ok) problems << ("should be refused: ${what}" as String)
        else if (!r.msg) problems << ("refused without a message: ${what}" as String)
        else if (r.crash) problems << ("no clear message, got '${r.msg}': ${what}" as String)
        if (!r.ok) rows().each { table, now -> if (now != before[table]) problems << ("refused but ${table} changed: ${what}" as String) }
    }
    /** Every row this firm has, table by table; only the change stamps are left out. */
    Map<String, List<String>> rows() {
        tables = tables ?: jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND COLUMN_NAME = 'FIRM_ID'", String)
        tables.collectEntries { t ->
            [t, jdbc.queryForList("SELECT * FROM \"${t}\" WHERE FIRM_ID = ?" as String, firm).collect { row -> row.findAll { k, v -> !(k in ['LAST_UPDATED', 'VERSION']) }.toString() }.toSorted()]
        }
    }
    static BigDecimal amount(def v) { ((v ?: 0.0G) as BigDecimal).setScale(2, java.math.RoundingMode.HALF_UP) }

    // ── users and firms ──────────────────────────────────────────────────────

    /** The seeded admin is sent to "change password" until this flag is off. */
    void unlockAdmin() { users.save(users.findByUsername('admin').get().tap { mustChangePassword = false }) }

    void newFirm() {
        TenantContext.clear()
        signIn('admin', ['ROLE_ADMIN'])
        ownerLogin = "dry${run}x${++seq}"
        Map r = send('/admin/firms', [firmName: "Dry Run ${seq}", username: ownerLogin, password: 'dry-run-1'])
        if (!r.ok) throw new IllegalStateException("firm not created: ${r.msg}")
        useFirm(users.findByUsername(ownerLogin).get().firmId, ownerLogin)
        cash = accounts.findAll().find { it.type == AccountType.CASH }.id
        bank = account('Main Bank', 'BANK').id
        loan = account('Term Loan', 'LIABILITY').id
    }
    void useFirm(Long id, String user, List<String> rights = FULL_ACCESS) {
        firm = id
        TenantContext.setUserId(id)
        signIn(user, rights)
    }
    static void signIn(String user, List<String> rights) {
        SecurityContextHolder.context.authentication =
            new UsernamePasswordAuthenticationToken(user, 'n/a', rights.collect { new SimpleGrantedAuthority(it) })
    }

    // ── sending forms ────────────────────────────────────────────────────────

    Map upload(String url, byte[] file, Map params = [:]) {
        def request = multipart(url).file(new MockMultipartFile('file', 'upload.bin', 'application/octet-stream', file))
        params.each { k, v -> if (v != null) request.param(k as String, v.toString()) }
        return answer(request)
    }
    /** Sends JSON; the reply carries either the saved data or an error text. */
    Map sendJson(String url, Map body) {
        def r = perform(httpPost(url).contentType('application/json').accept('application/json').content(new ObjectMapper().writeValueAsString(body))).response
        Map data = r.status < 400 && r.contentAsString ? new ObjectMapper().readValue(r.contentAsString, Map) : [error: "HTTP ${r.status}"]
        return [ok: !data.error, msg: data.error ?: 'saved', id: data.id as Long, data: data, crash: r.status >= 500]
    }
    Map send(String url, Map params = [:], MockHttpSession session = null) {
        def request = httpPost(url)
        params.each { k, v -> if (v != null) request.param(k as String, v.toString()) }
        if (session) request.session(session)
        return answer(request)
    }
    private Map answer(def request) {
        def result = perform(request)
        def flash = result.flashMap
        int status = result.response.status
        boolean saved = status < 400 && flash?.get('success') != null
        String msg = flash?.get('success') ?: flash?.get('error') ?: result.modelAndView?.model?.get('error') ?:
            bindingMessage(result) ?: (status >= 400 ? "HTTP ${status}" : null)
        boolean crash = !saved && (status >= 500 || (msg ?: '').toLowerCase().contains('something went wrong'))
        return [ok: saved, msg: msg, status: status, crash: crash, warning: flash?.get('warning')]
    }
    /** The app forgets the firm when a request ends, as it must; the next read here needs it again. */
    private def perform(def request) {
        Long current = TenantContext.getUserId()
        try { return mvc.perform(request).andReturn() }
        finally { current == null || current == -1L ? TenantContext.clear() : TenantContext.setUserId(current) }
    }
    private static String bindingMessage(def result) {
        def errors = result.modelAndView?.model?.values()?.find { it instanceof org.springframework.validation.BindingResult && it.hasErrors() }
        return errors?.allErrors?.collect { it.defaultMessage }?.join('; ')
    }
    Map page(String url) {
        def r = perform(httpGet(java.net.URI.create(url)))
        return [status: r.response.status, error: r.flashMap?.get('error') ?: r.modelAndView?.model?.get('error'), text: r.response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8), model: r.modelAndView?.model]
    }
    /** Sends the form and adds the id of the record it created. */
    private Map create(String url, Map params, def repository) {
        def before = repository.findAll()*.id as Set
        Map r = send(url, params)
        return r + [id: (repository.findAll()*.id as Set).minus(before).max()]
    }

    Map account(String name, String type, def opening = 0, Map more = [:]) {
        create('/accounts', [accountHolderName: name, type: type, openingBalance: opening,
                             bankName: type == 'BANK' ? 'SBI' : null] + more, accounts)
    }
    Map editAccount(Long id, Map change) {
        def a = accounts.findById(id).get()
        send("/accounts/${id}", [accountHolderName: a.accountHolderName, type: a.type.name(), openingBalance: a.openingBalance,
                                 bankName: a.bankName, accountNumber: a.accountNumber] + change)
    }
    /** opening > 0: we owe them; < 0: they owe us (as the form sends it). */
    Map party(String name, String type, def opening = 0, Map more = [:]) {
        create('/parties', [name: name, type: type, category: 'INDIVIDUAL', phone: '9876543210', address: 'Jaipur', openingBalance: opening] + more, parties)
    }
    Map editParty(Long id, Map change) {
        def p = parties.findById(id).get()
        send("/parties/${id}", [name: p.name, type: p.type.name(), category: 'INDIVIDUAL', phone: '9876543210', address: 'Jaipur',
                                maxTransactionAmount: p.maxTransactionAmount] + change)
    }
    Map product(String name, def gst = 0, def stock = 0, def rate = 0, Map more = [:]) {
        create('/products', [name: name, unit: 'kg', gstRate: gst, hsnCode: '1006', openingStock: stock, openingStockRate: rate] + more, products)
    }
    Map editProduct(Long id, Map change) {
        def p = products.findById(id).get()
        send("/products/${id}", [name: p.name, unit: p.unit, gstRate: p.gstRate, hsnCode: p.hsnCode, openingStock: p.openingStock,
                                 openingStockRate: p.openingStockRate, minStockLevel: p.minStockLevel] + change)
    }
    /** opt: date, paid, from ('CASH', account id or 'ADVANCE'), discount, remarks, invoice */
    Map bill(String type, Long party, Long product, def qty, def rate, Map opt = [:]) {
        create('/transactions', [partyId: party, productId: product, quantity: qty, rate: rate, type: type,
            discountAmount: opt.discount ?: 0, amountReceivedNow: opt.paid, paymentSource: opt.from ?: 'CASH',
            transactionDate: opt.date ?: today, remarks: opt.remarks, invoiceNumber: opt.invoice, customerName: opt.customer], transactions)
    }
    Map buy(Map opt = [:], Long party, Long product, def qty, def rate)  { bill('PURCHASE', party, product, qty, rate, opt) }
    Map sell(Map opt = [:], Long party, Long product, def qty, def rate) { bill('SALE', party, product, qty, rate, opt) }

    static final List<String> EDIT_FIELDS = ['partyId', 'productId', 'type', 'quantity', 'rate', 'discountAmount', 'initialAmount', 'initialAccountId', 'transactionDate',
        'dueDate', 'paymentTerms', 'ewayBillNumber', 'vehicleNumber', 'invoiceNumber', 'remarks', 'shippingAddress', 'dispatchFrom', 'customerName', 'customerPhone']
    /** Sends the edit form pre-filled with what the page shows, plus the change. A null value leaves the field out. */
    Map edit(Map change, Long id) {
        def form = page("/transactions/${id}/edit").model?.form
        if (!form) return [ok: false, msg: 'the edit page does not open', crash: true]
        send("/transactions/${id}/edit", EDIT_FIELDS.collectEntries { [it, form[it]] } + change.collectEntries { k, v -> [k, v instanceof Closure ? v.call() : v] })
    }
    /** opt: mode, account, date, remarks */
    Map pay(Map opt = [:], Long id, def amt) {
        send("/transactions/${id}/add-payment", [paymentAmount: amt, paymentMode: opt.mode ?: (opt.account ? 'ONLINE' : 'CASH'),
                                                 accountId: opt.account, paymentDate: opt.date, remarks: opt.remarks])
    }
    Map useAdvance(Map opt = [:], Long id, def amt) {
        send("/transactions/${id}/add-payment", [paymentAmount: 0, useAdvancePayment: true, advanceAmountPayment: amt, paymentDate: opt.date])
    }
    Map deletePayment(Long id, Closure which) {
        send("/transactions/${id}/delete-payment/${tx(id).paymentHistory.find(which).id}")
    }
    Map cashPayment(String type, Long party, def amt, Map opt = [:]) {
        create('/cash-payments', [partyId: party, type: type, amount: amt, paymentMode: opt.mode ?: (opt.account ? 'ONLINE' : 'CASH'), accountId: opt.account ?: cash,
                                  paymentDate: opt.date ?: today, description: 'Payment entry'], cashPayments)
    }
    Map receive(Map opt = [:], Long party, def amt) { cashPayment('RECEIVED', party, amt, opt) }
    Map give(Map opt = [:], Long party, def amt)    { cashPayment('PAID', party, amt, opt) }
    Map transfer(Map opt = [:], Long from, Long to, def amt) {
        create('/transfers', [fromAccountId: from, toAccountId: to, amount: amt, transferDate: opt.date, description: 'move'], transfers)
    }
    private static Map moneyForm(String dateField, Map opt, String category, def amt) {
        [(dateField): opt.date ?: LocalDate.now(), category: category, amount: amt, description: opt.description ?: 'Dry run entry', accountId: opt.account]
    }
    Map expense(Map opt = [:], String category, def amt) { create('/expenses', moneyForm('expenseDate', [account: cash] + opt, category, amt), expenses) }
    Map income(Map opt = [:], String category, def amt)  { create('/income', moneyForm('incomeDate', [account: cash] + opt, category, amt), incomes) }
    Map editExpense(Map change, Long id) {
        def e = inTx { def x = expenses.findById(id).get(); [x, x.account.id] }
        send("/expenses/${id}", moneyForm('expenseDate', [date: e[0].expenseDate, account: e[1], description: e[0].description] + change,
            (change.category ?: e[0].category.name()) as String, change.amount ?: e[0].amount))
    }
    Map editIncome(Map change, Long id) {
        def e = inTx { def x = incomes.findById(id).get(); [x, x.account.id] }
        send("/income/${id}", moneyForm('incomeDate', [date: e[0].incomeDate, account: e[1], description: e[0].description] + change,
            (change.category ?: e[0].category.name()) as String, change.amount ?: e[0].amount))
    }
    Map asset(Map opt = [:], String name, def cost) {
        create('/assets', [name: name, cost: cost, acquiredOn: opt.date ?: today, depreciationRatePercent: opt.rate ?: 0,
                           description: 'Dry run', paidFromAccountId: opt.account], assets)
    }
    Map note(Map opt = [:], String type, Long billId, def amt) {
        create('/credit-debit-notes', [noteType: type, originalTransactionId: billId, partyId: opt.party, noteDate: opt.date ?: today,
                                       amount: amt, quantity: opt.qty, reason: 'Goods returned'], notes)
    }
    Map cancel(Long billId) { send("/transactions/${billId}/cancel") }
    /** opt.entry: correct this loan entry instead of adding one. */
    Map takeLoan(Map opt = [:], def amt) {
        send('/loan-receive', [loanAccountId: opt.loan ?: loan, bankAccountId: opt.account ?: bank, amount: amt, receiveDate: opt.date, entry: opt.entry])
    }
    Map repayLoan(Map opt = [:], def principal, def interest = 0) {
        send('/loan-repay', [loanAccountId: opt.loan ?: loan, bankAccountId: opt.account ?: bank, principal: principal, interest: interest, paymentDate: opt.date, entry: opt.entry])
    }
    Map repayLoan(def principal, def interest) { repayLoan([:], principal, interest) }
    Map deleteLoanEntry(Long id) { send("/loans/${id}/delete") }
    /** The loan entries on the Accounts page, newest first. */
    List<Map> loanEntries() { page('/accounts').model.loanEntries }

    // ── reading ──────────────────────────────────────────────────────────────

    def inTx(Closure body) { new TransactionTemplate(txManager).execute { body.call() } }

    def tx(Long id) {
        inTx {
            def t = transactions.findById(id).get()
            t.paymentHistory.each { it.account?.id }; t.lineItems?.size(); t.party.name; t.product?.name
            return t
        }
    }
    BigDecimal due(Long id) { def t = tx(id); amount(t.amount - (t.paymentHistory.sum { it.amount } ?: 0.0G)) }
    /** Ledger balance of an account by name: debit positive. */
    BigDecimal book(String name) { signed(accounts.findAll().find { it.accountHolderName == name }) }
    BigDecimal book(Long id) { signed(accounts.findById(id).get()) }
    private BigDecimal signed(def account) {
        if (account == null) return 0.0G
        BigDecimal natural = ledger.accountBalance(account, START, today)
        return amount(account.category.name() in ['ASSET', 'EXPENSE'] ? natural : -natural)
    }
    BigDecimal onPage(Long id) { amount(inTx { accountService.computeBalance(accounts.findById(id).get()) }) }
    BigDecimal stock(Long productId) { amount(inventory.getQuantitiesByProductId([productId])[productId]) }
    BigDecimal profit(LocalDate from = START, LocalDate to = today) { amount(ledger.getProfitAndLoss(from, to).netProfit) }
    def partyOf(Long id) { parties.findById(id).get() }
    /** What the party owes us (+) or we owe them (−), everything counted. */
    BigDecimal net(Long id) { def p = partyOf(id); amount(p.currentBalance - p.advanceBalance) }

    /** Everything an owner or accountant could compare, as flat name → amount. */
    Map<String, BigDecimal> picture(boolean byMonth = false) {
        Map<String, BigDecimal> p = new TreeMap<>()
        ledger.getTrialBalance(today).rows.each { p["ledger ${it.account.accountHolderName}" as String] = amount(it.dr - it.cr) }
        parties.findAll().each {
            p["dues of ${it.name}" as String] = amount(it.currentBalance)
            p["advance of ${it.name}" as String] = amount(it.advanceBalance)
        }
        inventory.getProductWiseSummary().stockSummary.each {
            p["stock of ${it.productName}" as String] = amount(it.quantity)
            p["stock value of ${it.productName}" as String] = amount(it.stockValue)
        }
        def flow = statements.getMoneyFlow(START, today)
        p['money came in'] = amount(flow.totalIn); p['money went out'] = amount(flow.totalOut)
        accountService.getAllAccounts().each { p["page balance of ${it.accountHolderName}" as String] = onPage(it.id) }
        if (byMonth) (0..14).each { m ->
            LocalDate first = today.withDayOfMonth(1).minusMonths(m)
            p["profit of ${first.toString()[0..6]}" as String] = profit(first, first.plusMonths(1).minusDays(1))
        }
        p.entrySet().removeIf { it.value == 0.00G }
        return p
    }

    void verifyBooks(String when = '') {
        new BookChecks(this).run().each { problems << ("${when}${it}" as String) }
    }
}
