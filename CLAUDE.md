# Trading App — Project Rules

## Project Knowledge

- Load the `trading-app` skill (`.claude/skills/trading-app/SKILL.md`) before any work here; it holds the module map, business rules, journal map, build and test baseline
- All knowledge for this project lives in that folder. Do not use `~/.claude/profiles/` or auto-memory for it; save new facts and decisions there
- Personal project: no office profiles, skills, trackers or accounts here; before any commit or push read `references/git-identity.local.md` in that skill

## Core Principles

- Do what has been asked; nothing more, nothing less
- NEVER create files or documentation unless needed or explicitly requested — prefer editing existing files
- NEVER save working files or tests to root — use `/src`, `/docs`, `/scripts`
- ALWAYS read a file before editing it
- NEVER commit secrets, credentials, or .env files
- Keep files under 500 lines
- Validate input at system boundaries

## Build & Test

- Use JDK 17: `export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64` (default java is 1.8)
- ALWAYS run the tests of the area of impact after code changes (`python3 -I .claude/skills/trading-app/scripts/impact.py --run`); all tests only when it says ALL
- ALWAYS verify build succeeds before committing (`./mvnw -q -o verify -DskipTests`)

## Attribution

- NEVER add a `Co-Authored-By` trailer to commits (`.claude/settings.json` has `attribution.commit` empty)
