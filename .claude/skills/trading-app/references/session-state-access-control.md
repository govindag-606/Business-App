# Session state — Access control work (handover)

Written 2026-12-31 at compaction limit. Fresh session should resume from here.

## User's words (verbatim)
> "ye btao ki mujhe access control pr kaam krna hai.. admin ke, user ke.. admin user ke access ko change kr ske like add and remove buttons is it how it should be ?"

So: user wants ADMIN to be able to change what each USER can access. They asked whether "add/remove buttons" is the right UI pattern. They have NOT yet approved a specific design — only asked the shape question. Next session must confirm scope before building.

## Proven facts (verified this session)
- Branch `feature/standardise`, git clean, last two commits pushed:
  - `15b0f43` feat: force change-password on first login for seeded admin (verifier CONFIRMED 10/10; tests 208/0/0/2)
  - `d5e70a5` docs: record force-change-password in open-issues + reusable-functions (verifier CONFIRMED; docs only)
- `User` entity already has: `role` field (ADMIN/USER), `active`, `mustChangePassword` (just added), `passwordHash`.
- `AdminUserController` already exists with ADMIN-gated routes incl. `/admin/users/{id}/change-password`.
- `@PreAuthorize("hasRole('ADMIN') or @userService.isCurrentUser(#id)")` pattern is in use.
- Tenancy via Hibernate `@TenantId` + `TenantContext` is established.
- Tests baseline: 208/0/0/2 under JDK17.

## FROZEN DESIGN (owner-approved 2026-12-31)
- **Role** (replaces USER): VIEWER / EDITOR / ADMIN — hierarchical, controls transaction view/edit/delete.
- **Capabilities** (independent checkboxes): CAN_EXPORT, CAN_BACKUP_RESTORE, CAN_IMPORT_BILL, CAN_MANAGE_USERS.
- **ADMIN** → all capabilities implicit (short-circuit in `PermissionService.has`).
- **Scope**: per-firm (tenant-scoped).
- **UI**: users list + row actions (Edit / Deactivate / Reset password).
- **Audit**: new `permission_audit` table (who/what/when/old/new, tenant-scoped).
- **Migration**: existing `USER` rows → `EDITOR`.

Live run state (stages, progress): `.claude/runs/2026-12-31-access-control/state.md`.

## Rules carried forward
- Flag auth/authz human review at commit time.
- Last-admin cannot self-demote / self-deactivate / remove own CAN_MANAGE_USERS.
- JDK17, test after each stage, verify before commit, baseline 208/0/0/2 must not regress.

## DONE 2026-12-31 (uncommitted, awaiting owner review before commit)
- Flyway V8: `parent_firm_user_id` on `app_user`, `FIRM`→`FIRM_ADMIN` backfill, `user_capability`, `permission_audit`.
- Entities/repos: `User.parentFirmUserId`, `UserCapability`, `PermissionAudit`; `Roles`, `Capabilities`; `UserRepository.findByParentFirmUserId*`, `findFirmOwners`, `countByRoleAndParentFirmUserIdAndActiveTrue`, `countByRoleAndActiveTrue`; `UserCapabilityRepository`, `PermissionAuditRepository`.
- Tenancy: `TenantInterceptor` resolves sub-users to owner id.
- Auth: `UserDetailsServiceImpl` grants `ROLE_*` + hierarchy + `CAP_*` (FIRM_ADMIN all caps); login blocks sub-users of inactive/deleted owner; `TemplateContextAdvice` exposes role/capability flags.
- Security config: `@EnableMethodSecurity` added (existing `@PreAuthorize` was silently ignored before); `/firm/users/**` → `CAP_MANAGE_USERS`, `/backup/**` → `CAP_BACKUP_RESTORE`, `/transactions/export` → `CAP_EXPORT`, `/transactions/import-bill/**` → `CAP_IMPORT_BILL`, `/me/**` → authenticated.
- Delete endpoints (@PreAuthorize `hasRole('FIRM_ADMIN')`): cash payment, txn payment, asset, income, expense, product, document, account transfer.
- FIRM_ADMIN workflow: `FirmUserController` + `FirmUserService` + `SubUserForm`; templates `firm-users.html`, `firm-user-form.html`; audit on every role/capability/active change.
- Self-service: `/me/change-password` (SelfServiceController) + `MustChangePasswordInterceptor` redirects here now.
- Super-admin firm delete cascades to sub-users; `admin-users.html` filters firm-owner actions by `role == FIRM_ADMIN AND parentFirmUserId IS NULL`.
- FY close: only firm OWNER; rejected for sub-users.
- Tests: `role: "FIRM"` → `"FIRM_ADMIN"` in `FinancialYearCloseTest`, `BackupSchedulerTenantIsolationTest`. Baseline 208/0/0/2 preserved. Build + verify green.
- Docs: `open-issues.md` adds AC-1 (gate create/edit for VIEWER) + AC-2 (sub-users not in backup); `routes.md`, `module-map.md`, `reusable-functions.md` updated.

## Repo rules still in force
- JDK17 (`export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64`), `./mvnw -q -o test` after changes, `./mvnw -q -o verify -DskipTests` before commit.
- Commit identity: `-c user.email=govindagra2002@gmail.com -c user.name="Govind Agarwal"`.
- Push: `GIT_SSH_COMMAND="ssh -o UserKnownHostsFile=$HOME/.ssh/known_hosts.old -o BatchMode=yes" git push origin feature/standardise`.
- Verifier CONFIRMED on current HEAD required before every push (session hook enforces).
- No `Co-Authored-By` trailer. No `gh` CLI. No github-rxlogix alias. No force-push.
- Load `trading-app` skill at start of fresh session.
