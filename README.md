# Trading App

Single-firm (or multi-firm) bookkeeping and GST app for an Indian trading business.
Spring Boot 3 · Java 17 · Groovy 4 · Thymeleaf · H2 (file) · Flyway · Hibernate `@TenantId`.

## Run
```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
./mvnw spring-boot:run        # http://127.0.0.1:8080
./mvnw -q -o test             # offline test run
./mvnw -q -o verify -DskipTests
```

## Pages to open in a browser
- `docs/index.html` — the whole app on one page: what it does and how it is built
- `docs/testing/index.html` — what was tested, on which commit, and how to run it again
- `docs/issues/index.html` — open decisions and jobs

## Where the HSN list comes from
- Official source: GST portal, <https://tutorial.gst.gov.in/downloads/HSN_SAC.xlsx> (HSN codes for goods, SAC codes for services; no GST rates)
- In the app: `src/main/resources/hsn-sac.tsv`, made from the file of 1 Jan 2027; the search works without internet
- The list does not update itself. When the portal has a newer file, download it, run this, run `HsnListTest` and start the app again:
```bash
python3 -I scripts/hsn-list.py HSN_SAC.xlsx "1 Jan 2027"   # the date the portal last changed the file
```

## Where the knowledge lives
- `.claude/skills/trading-app/SKILL.md` — entry point; project rules and map
- `.claude/skills/trading-app/references/architecture.md` — layers, tenancy, security, tables
- `.claude/skills/trading-app/references/domain-rules.md` — GST, advances, FY, invoice numbering
- `.claude/skills/trading-app/references/journal.md` — chart of accounts, posting per event
- `.claude/skills/trading-app/references/module-map.md` — where to look for a problem
- `.claude/skills/trading-app/references/routes.md` — URL → controller
- `.claude/skills/trading-app/references/open-issues.md` — one-liner tracker
- `docs/archive/2026-architecture/` — older design notes, no longer kept up to date

Private repo; data under `./data/` and `./backups/` is git-ignored.
