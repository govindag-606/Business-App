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
- `docs/index.html` — what the app is, for an owner, an interviewer or a new developer
- `docs/testing/index.html` — what was tested, on which commit, and how to run it again
- `docs/issues/index.html` — open decisions and jobs

## Where the knowledge lives
- `.claude/skills/trading-app/SKILL.md` — entry point; project rules and map
- `.claude/skills/trading-app/references/architecture.md` — layers, tenancy, security, tables
- `.claude/skills/trading-app/references/domain-rules.md` — GST, advances, FY, invoice numbering
- `.claude/skills/trading-app/references/journal.md` — chart of accounts, posting per event
- `.claude/skills/trading-app/references/module-map.md` — where to look for a problem
- `.claude/skills/trading-app/references/routes.md` — URL → controller
- `.claude/skills/trading-app/references/open-issues.md` — one-liner tracker
- `docs/architecture/` — longer-form design notes

Private repo; data under `./data/` and `./backups/` is git-ignored.
