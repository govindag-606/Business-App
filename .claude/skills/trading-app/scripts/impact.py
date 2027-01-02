#!/usr/bin/env python3
"""Area of impact of the local change: who calls it, and which tests cover it.
  impact.py                 show callers and the picked tests (read only, 1 second)
  impact.py --run           run only those, in a copy, side by side
  impact.py --run --only CN-22,CN-20    while you work: just the cases of this fault
  impact.py --run --also FY,CP-07,JournalServiceTest    add what the callers tell you
  impact.py --all           everything; once, just before a commit
  impact.py --run file...   for these files instead of the local change
Never builds in the repo: the owner's app may be running from target/."""
import os, re, shutil, subprocess, sys, tempfile, time
import xml.etree.ElementTree as X
from pathlib import Path

REPO = Path(__file__).resolve().parents[4]
WORK = Path(tempfile.gettempdir()) / f'trading-app-tests-{os.getuid()}'
JAVA = '/usr/lib/jvm/java-17-openjdk-amd64'
PLAN = 'docs/end-to-end-test-cases.txt'

# file name -> case groups (or single cases) of the plan, test classes. Every rule that fits counts. ALL = no small area.
RULES = [
    (r'^(JournalService|JournalEntry|JournalLine|TenantInterceptor|CurrentTenantResolver|TenantAwareRepository|Account|HibernateConfig|WebConfig|TradingApplication|pom|application)\.', 'ALL', ''),
    (r'^(layout|error|login)\.|^(Login|WellKnown)Controller', 'RP-01 RP-02 SC-17', ''),
    (r'^(Settings|FirmSettings|firm-settings)', 'FY RP-01 SC-17', ''), (r'^AjaxController', 'PA PR PM', ''), (r'^AdminController', 'SC', ''), (r'^journal-reconciliation', 'CA-08 RP-01', ''),
    (r'^(Party|party|parties)(?!Ledger|Reconc)', 'PA CP EQ', 'BalanceCalculatorTest'),
    (r'^PartyReconciliation|^party-reconciliation|^Settlement', 'EQ CP', ''),
    (r'^HsnList|^hsn-sac|^search-select', 'PR-11 BI-16', 'HsnListTest'),
    (r'^(Product|product)|^Inventory|^inventory|^StockAlert', 'PR TX TE CN', ''),
    (r'^Transaction(Service|Controller|Validator|\.)|^transaction-(form|edit)|^BillVoucher|^InvoiceLineItem', 'TX TE PM CA CN ST', 'TransactionGstRulesTest TransactionDiscountTest GstAndPaymentDateTest'),
    (r'^Transaction(Query|Filter|Export)|^transactions\.', 'RP', 'CsvBundleExportTest'),
    (r'^(GstCalculator|InvoiceSequence|InvoiceCounter|AmountInWords)|^invoice', 'TX CN SC-18', 'GstCalculatorTest TransactionInvoiceEligibilityTest InvoiceEligibilityIntegrationTest AmountInWordsTest'),
    (r'^Payment|^TransactionPayment|^transaction-payment', 'PM TE-18 CA CN-06 CN-10 EQ BR', 'GstAndPaymentDateTest'),
    (r'^Advance|^CashPayment|^cash-payment|^PartyLedgerAccount|^BalanceCalculator', 'CP PM CA EQ ST', 'AdvanceBalanceCalculatorTest AdvanceJournalTest BalanceCalculatorTest'),
    (r'^CreditDebitNote|^credit-debit', 'CN CA PR', ''),
    (r'^BillCancellation', 'CA CN', ''),
    (r'^Bill(Import|Commit|Text|Line|Name|Draft)|^bill-import', 'BI EQ-05 EQ-14 EQ-15 CA-07', 'BillImportServiceTest BillTextParserTest SampleInvoicesParseTest'),
    (r'^Account(Service|Controller|Transfer)|^account|^transfer|^Loan|^loan', 'AC TR LN', 'DuplicateAccountNumberTest'),
    (r'^(BankStatement|Reconciliation|TransactionReconciliation)|^reconciliation', 'BR', ''),
    (r'^(Expense|expense)', 'EX', ''), (r'^(Income|income)', 'IN', ''), (r'^(Asset|asset)', 'AS', 'AssetValueAtTest'),
    (r'^(Ledger(Report|Group|Csv)|Statement|Report|DailyLedger|Dashboard|Search|JournalReconciliation|Csv|Inr)|^(balance-sheet|pnl|trial|day-book|daily|dashboard|reports|search)', 'RP EQ', 'OwnerAndAccountantViewTest JournalServiceTest'),
    (r'^FinancialYear', 'FY ST', 'FinancialYearCloseTest FinancialYearsTest'),
    (r'^ChartOfAccounts', 'AC RP', 'ChartOfAccountsSeederTest'),
    (r'^(Backup|DataPortability|FirmBackup|FullBackup|FirmSettings|Document|backup|data-admin|V\d+__)', 'SC-05 SC-08 SC-09 SC-10 SC-11 SC-14 SC-15 SC-19 SC-20', 'BackupFaultsTest OldBackupUpgradeTest DataPortabilityFKIntegrityTest DataPortabilityRoundTripTest CsvBundleExportTest BackupSchedulerTest BackupSchedulerTenantIsolationTest'),
    (r'^(Security|SignedIn|Login|Roles|Capabilities|MustChange|User|FirmUser|AdminFirm|AdminUser|SelfService|Permission|Firm\.|firm-user|admin-|TemplateContext|GlobalException)', 'SC', 'StaffAccessTest AdminFirmUserCapabilityTest'),
    (r'^InputValidator', 'TX PA PR EX IN AC BI-05', ''),
]
def sh(*a): return subprocess.run(a, cwd=REPO, capture_output=True, text=True).stdout
def ids(): return re.findall(r'(?m)^([A-Z]{2}-\d\d)  ', (REPO / PLAN).read_text(encoding='utf-8'))
def rules(name): return [(c.split(), t.split()) for p, c, t in RULES if re.search(p, name)]
def callers(path):
    return [] if not path.endswith('.groovy') else [f for f in sh('git', 'grep', '-lw', Path(path).stem, '--', 'src/main').split('\n') if f and f != path]

def touched(f):
    """Cases of a dry-run file whose lines differ from the last commit."""
    lines, found = (REPO / f).read_text(encoding='utf-8').split('\n'), set()
    for start, n in re.findall(r'(?m)^@@ .*?\+(\d+)(?:,(\d+))? @@', sh('git', 'diff', '-U0', 'HEAD', '--', f)):
        for i in range(int(start), int(start) + max(int(n or 1), 1)):
            for l in reversed(lines[:i]):
                case = re.search(r"(?:check|same|ask)\('([A-Z]{2}-\d\d)'", l)
                if case: found.add(case[1])
                if case or re.match(r'    (private |static |void |Map )', l): break
    return found

def pick(files):
    cases, tests = set(), set()
    def add(found):
        for c, t in found: cases.update(c); tests.update(t)
    for f in files:
        name = Path(f).name
        if f.startswith('src/test/'):
            if '/dryrun/' in f:
                hit = touched(f); cases.update(hit)
                if not hit: print(f'{name}: a helper of the cases changed; name the cases that use it with --also')
            elif name.endswith('Test.groovy'): tests.add(Path(f).stem)
            continue
        if not f.startswith('src/main/') and name != 'pom.xml': continue
        found, by = rules(name), callers(f)
        print(f"{f.replace('src/main/', '')}\n    called by: {', '.join(sorted(Path(b).stem for b in by)) or '-'}")
        if not found:
            found = [r for b in by for r in rules(Path(b).name) if r[0] != ['ALL']]
            print('    no rule of its own: ' + ('taken from its callers' if found else 'NOT COVERED, look at it and use --also or --all'))
        add(found)
        if f.endswith('.html'): cases.update(['RP-01', 'RP-02', 'SC-17'])
        if '/db/migration/' in f: cases.add('RP-02')
    return cases, tests

def expand(groups):
    known = ids(); return [i for i in known if i in groups or i[:2] in groups]

def mirror(src, dst, skip=()):
    """Makes dst (always inside WORK) the same as src. Returns the files that changed."""
    assert WORK in dst.parents
    if src.is_file():
        dst.parent.mkdir(parents=True, exist_ok=True); a = src.stat(); b = dst.stat() if dst.exists() else None
        if not b or (a.st_size, int(a.st_mtime)) != (b.st_size, int(b.st_mtime)): shutil.copy2(src, dst); return [src.name]
        return []
    dst.mkdir(parents=True, exist_ok=True); names = {x.name for x in src.iterdir() if x.name not in skip}; changed = []
    for old in dst.iterdir():
        if old.name not in names: changed.append('deleted'); shutil.rmtree(old) if old.is_dir() and not old.is_symlink() else old.unlink()
    for n in names: changed += mirror(src / n, dst / n, skip)
    return changed

def run(cases, tests):
    t0 = time.time(); env = dict(os.environ, JAVA_HOME=JAVA); app = WORK / 'app'; app.mkdir(parents=True, exist_ok=True)
    changed = [f for x in ('src', 'pom.xml', 'mvnw', '.mvn', 'scripts', 'docs') for f in mirror(REPO / x, app / x, ('bill-samples',))]
    if 'deleted' in changed and (app / 'target').exists(): shutil.rmtree(app / 'target')      # Maven leaves the built copy of a deleted file behind
    stamp = app / 'target/compiled'; code = not stamp.exists() or any(f.endswith(('.groovy', 'pom.xml')) for f in changed)      # Groovy always compiles everything
    if code: stamp.unlink(missing_ok=True)
    goals = ['test-compile'] if code else ['resources:resources', 'resources:testResources']
    c = subprocess.run(['./mvnw', '-q', '-o', *goals], cwd=app, env=env, capture_output=True, text=True)
    if c.returncode: stamp.unlink(missing_ok=True); print('\n'.join([l for l in c.stdout.split('\n') if 'ERROR' in l or '.groovy' in l][:15])); return 1
    stamp.touch(); print(f'{"compiled" if code else "nothing to compile"} after {time.time() - t0:.0f} s')
    split = lambda all_, n: [p for p in (all_[i::n] for i in range(n)) if p]
    parts = [('cases', p) for p in split(cases, 1 if len(cases) <= 12 else 2 if len(cases) <= 40 else 3)] + [('tests', p) for p in split(tests, 1 if len(tests) <= 8 else 3)]
    jobs = []
    for n, (kind, p) in enumerate(parts):
        d = WORK / f'part{n}'; mirror(app, d, ('surefire-reports', 'bill-samples', 'dry-run-report.txt'))
        samples = REPO / 'src/test/resources/bill-samples'; link = d / 'target/test-classes/bill-samples'
        if samples.is_dir() and not link.exists(): link.symlink_to(samples)
        what = ['-Dtest=EndToEndDryRunTest', '-Ddry.only=' + ','.join(p)] if kind == 'cases' else ['-Dtest=' + ','.join(p)]
        jobs.append((kind, p, d, subprocess.Popen(['./mvnw', '-q', '-o', 'surefire:test', *what, '-DargLine=-XX:TieredStopAtLevel=1 -XX:+UseParallelGC'],
                                                  cwd=d, env=env, stdout=open(d / 'out.log', 'w'), stderr=subprocess.STDOUT)))
    bad, done = 0, {'cases': 0, 'tests': 0, 'skipped': 0}
    for kind, p, d, job in jobs:
        rc = job.wait(); report = d / 'target/dry-run-report.txt'; failed = 0
        if kind == 'cases' and report.exists():
            lines = report.read_text(encoding='utf-8').split('\n')[1:]
            done['cases'] += sum(l.startswith('pass') for l in lines); text = [l for l in lines if l.strip() and not l.startswith('pass')]
            failed = sum(l.startswith('FAIL') for l in text); print('\n'.join(l[:400] for l in text[:40]), end='\n' if text else '')
        else:
            for f in (d / 'target/surefire-reports').glob('TEST-*.xml'):
                r = X.parse(f).getroot(); done['tests'] += int(r.get('tests')); done['skipped'] += int(r.get('skipped'))
                for c in r.iter('testcase'):
                    for b in c.findall('failure') + c.findall('error'): failed += 1; print('FAIL', c.get('classname').split('.')[-1], c.get('name'), (b.get('message') or '')[:300])
        if rc and not failed: failed = 1; print(f'FAIL part did not finish, see {d}/out.log')
        bad += failed
    print(f"{done['cases']} cases passed, {done['tests']} other tests run ({done['skipped']} skipped), {bad} failed, {time.time() - t0:.0f} s")
    return 1 if bad else 0

def main(a):
    take = lambda o: a.pop(a.index(o) + 1).replace(',', ' ').split() if o in a else []
    also, only = take('--also'), take('--only')
    files = [x for x in a if not x.startswith('--')] or sorted(set(sh('git', 'diff', '--name-only', 'HEAD').split() + sh('git', 'ls-files', '-o', '--exclude-standard').split()))
    every = [f.stem for f in (REPO / 'src/test').rglob('*Test.groovy') if f.stem != 'EndToEndDryRunTest']
    groups, tests = ({'ALL'}, set()) if '--all' in a else (set(), set()) if only else pick(files)
    for x in also + only: (groups if re.fullmatch(r'[A-Z]{2}(-\d\d)?|ALL', x) else tests).add(x)
    cases, tests = (ids(), sorted(every)) if 'ALL' in groups else (expand(groups), sorted(tests & set(every)))
    print(f"tests: {' '.join(sorted(groups)) or '-'} = {len(cases)} of {len(ids())} cases; {len(tests)} of {len(every)} classes {' '.join(tests) if len(tests) < len(every) else ''}")
    unknown = [x for x in also + only if x != 'ALL' and x not in every and not any(x in (i, i[:2]) for i in ids())]
    if unknown: print('NOT FOUND:', ' '.join(sorted(unknown))); return 2
    if not ('--run' in a or '--all' in a): return 0
    if not cases and not tests: print('NOTHING RUN: no test was picked'); return 2
    return run(cases, tests)
sys.exit(main(sys.argv[1:]))
