---
name: trading-app
description: Project knowledge for the Trading App (Spring Boot 3 + Groovy 4 bookkeeping and GST app for an Indian trading firm). Use for any bug, feature, review, test, commit/push or question in this repo: party, buyer, supplier, transaction, sale, purchase, invoice, bill, GST, CGST/SGST/IGST, payment, payment date, advance, opening balance, cash/bank, journal, ledger, P&L, balance sheet, trial balance, FY close, financial year, bill PDF import, stock, backup. Personal project, kept apart from office work.
---

# Trading App

All knowledge for this project lives in this folder (`.claude/skills/trading-app/`) inside the repo. Do not create or use
any profile under `~/.claude/profiles/` or auto-memory for it, and do not load office skills, trackers or house style here.

## Snapshot (checked 2027-01-01, branch feature/standardise 5023717)
- Web app for one or more firms (each firm = a FIRM user, data split by Hibernate `@TenantId`): parties, products/stock,
  SALE/PURCHASE transactions with GST tax invoices, payments and advances, cash/bank/loan accounts, expenses, income, assets,
  bill-PDF import, bank reconciliation, FY close, backups/CSV export.
- Every money event also posts a balanced double-entry voucher (`JournalService.post`, same DB transaction, fail-hard);
  P&L, balance sheet, trial balance, day book and account ledger read `journal_line`.
- Screens speak the owner's words; Tally names and CSV are one click away (`util/LedgerGroup`). Pages for people: `docs/index.html` (pitch), `docs/testing/`, `docs/issues/`, `docs/improvements/` (ideas only, no faults).
- Spring Boot 3.2.11, Java 17, Groovy 4 (all code Groovy), Thymeleaf + `layout.html`, Spring Security form login, H2 file DB `./data/tradingdb`,
  schema by Flyway (`db/migration/V<n>__*.sql`, `ddl-auto=validate`, since 2026-12-28). Runs only on 127.0.0.1:8080. No CI, no server, no tracker.
- Owner: Govind Agarwal (only committer). Remote `git@github.com:govindag-606/Business-App.git`; `main` is old (2026-02-25), work is on `feature/standardise`.
- Not tracked: `references/*.local.md` (machine and account details) and `.claude/runs/` (run state files).

## Read next — pick by task
| Task | File |
|---|---|
| Where is X / what can break | `references/module-map.md` |
| Layers, tenancy, security, config, tables | `references/architecture.md` |
| URL → controller | `references/routes.md` |
| Business/accounting rules (GST, advances, FY, invoice no., bill import) | `references/domain-rules.md` |
| Journal / chart of accounts / which event posts what | `references/journal.md` |
| Symptom → known cause | `references/known-patterns.md` |
| Existing helper before writing code | `references/reusable-functions.md` |
| Build, run, tests, baseline failures | `references/build-test.md` |
| Owner's open issues and decisions | `references/open-issues.md` |
| Before any commit or push: identity, SSH host, push command | `references/git-identity.local.md` (local only) |

## Must-follow
1. Project `CLAUDE.md` rules apply (JDK 17, build before commit, no `Co-Authored-By`, files < 500 lines).
   A change is clean when it adds no new failure or error to the baseline in `build-test.md`. No new dependency without approval.
   Impact first: run `scripts/impact.py` of this skill before the first edit, write down callers and picked tests, then test only those (Test policy in `build-test.md`).
   Faults found on the way become rows in `open-issues.md`; they do not join the running job unless they block it.
2. Never stage `data/`, `backups/`, `src/test/resources/bill-samples/` (real customer bills), `.idea`, `.vscode`, `*.local.md`.
3. Money is BigDecimal with `setScale(2, HALF_UP)`; validate inputs with `InputValidator`; lock party with `findByIdForUpdate` before balance changes;
   every new money flow must post a journal voucher in the same transaction.
4. Auth, tenancy, backup/restore (runs SQL), CSRF (disabled) changes: flag for human review. Keep `server.address=127.0.0.1`.
5. Commit, push, PR: ask the owner first, then follow `references/git-identity.local.md` exactly. Message style `fix:|feat:|refactor:|docs:|test: summary`.
6. Owner wants root-cause fixes, explained in plain terms; for Indian GST/accounting semantics ask rather than guess.
7. Multi-step job: keep a state file in `.claude/runs/<date>-<job>/state.md` (at most 60 lines) and re-read it after a compaction.
   A verifier reviews every diff before commit. One job per session.
8. Issue/fix documentation is one line: `open-issues.md` rows stay a single short sentence (what + where), commit messages a single summary line (details go in the diff). Do not write per-fix notes, run logs or long "why" paragraphs. Focus is the code change, not its write-up.

## Keep this skill true
- Code wins. When a fact here is wrong, fix the one line where it lives and note the date.
- New bug with a new cause → add a row to `known-patterns.md`; a module the map didn't point to → fix `module-map.md`.
- After big merges or every ~60 days: re-check `build-test.md` baseline, `routes.md`, `open-issues.md`.
- One-off ticket details do not go here; durable rules and decisions do.
