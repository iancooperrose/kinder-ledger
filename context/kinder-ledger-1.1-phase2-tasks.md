# v1.1.0 Phase 2 — Task Plan: users, roles, single-use passwords, expenses

From `kinder-ledger-1.1-plan.md` §4.2, §5, §6 Phase 2 and §7, and decisions D-30–D-38, D-51, D-58, D-62, D-71, D-73, D-75, D-89–D-91, D-99 and D-102.

- **Branch:** `v1.1/phase-2`, cut from `v1.1/phase-1`.
- **Commit message:** `v1.1-P2: users, roles, single-use passwords, expenses`.
- **Rule 0 (Phase 1) still applies:** don't touch the live stack, `./data`, `certs/`, the root `.env` or the frozen `ops/*.sh`. `ledger-backup/backup.sh` stays byte-identical to `ops/backup.sh`.

## What exists today (checked in the code)
- **Roles:**
  - The role column is text with the inline check `app_user_role_check` (V1).
  - The `app_user_owner_scope` constraint ties READ_OWN to `owner_id`.
  - Kotlin has `enum class Role { ADMIN, READ_ALL, READ_OWN }` in `ledger-api/.../auth/Users.kt`.
- **User lists** (9 users today) appear in:
  - V1;
  - `ApiClient.USERS`;
  - `LedgerLoadTest` (`shouldBe 9L`);
  - `ops/smoke.sh` at about lines 186–188;
  - the UI's `TestUser` and `stubs/users.json`.

  The frozen seed has no users.
- **Password change already works:**
  - `must_change_password` drives the `pwd_change` JWT claim.
  - The API's `SecurityConfig` maps that claim to `PASSWORD_CHANGE_REQUIRED`, which allows only `POST /auth/password` and `GET /me`; everything else gets 403 `password-change-required`.
  - The UI's `PasswordChangeFilter` forces `/password`.
  - `token_version` revokes old tokens (D-62).
- **The writer already records the actor:** `audit_event.username = actor`, the commit message is `create <id> by <actor>: <desc> <amount>`, and the author is `<actor>`. So an expense is just `TransactionService.create(actor=contributor, SPENDING, WITHDRAWAL)`.
- **Backups:** the users backup keeps only `username, role, owner_id, enabled`. The new columns take their defaults on restore, so Phase 2 doesn't change backups.

## WP1 — Flyway V3 and the user model
1. New `ledger-api/src/main/resources/db/migration/V3__contributors_single_use.sql`:
```sql
-- v1.1 Phase 2: CONTRIBUTOR role (D-102), micah and nora (D-89), single-use passwords (D-91, D-99), report prefs (Phase 4).
alter table app_user drop constraint app_user_role_check;
alter table app_user add constraint app_user_role_check check (role in ('ADMIN', 'CONTRIBUTOR', 'READ_ALL', 'READ_OWN'));
update app_user set role = 'CONTRIBUTOR', updated_at = now()
 where username in ('michelle', 'matt', 'aimee', 'kristin', 'laurel') and role = 'READ_ALL';
insert into app_user (username, role, owner_id) values ('micah', 'CONTRIBUTOR', null), ('nora', 'CONTRIBUTOR', null)
    on conflict (username) do nothing;
alter table app_user
    add column email               text,
    add column email_enabled       boolean not null default false,
    add column slack_enabled       boolean not null default false,
    add column password_single_use boolean not null default false,
    add column password_issued_at  timestamptz,
    add constraint app_user_single_use_issued check (not password_single_use or password_issued_at is not null);
-- 1.0 temporary passwords not yet used (and an unchanged ADMIN_INITIAL_PASSWORD) become single-use from the upgrade.
update app_user set password_single_use = true, password_issued_at = now()
 where must_change_password and password_hash is not null;
```
   Check the actual constraint name in V1 and the columns (`updated_at`, etc.) before relying on them.
2. `auth/Users.kt`:
   - `Role` becomes `ADMIN, CONTRIBUTOR, READ_ALL, READ_OWN`. `CurrentUser.scope` is unchanged (`else -> All`). Add `canAddExpense` (ADMIN or CONTRIBUTOR).
   - `AppUser` gains `passwordSingleUse: Boolean = false` and `passwordIssuedAt: Instant? = null`. Don't map the email columns yet (Phase 4).
   - `findAll` orders by role (ADMIN, CONTRIBUTOR, READ_ALL, READ_OWN), then username.
   - `setPassword(username, hash, mustChange, singleUse, issuedAt)` also sets the two new columns, and still bumps `token_version`.
   - New `consumeSingleUse(username, hash): Boolean`: `update app_user set password_hash = null, updated_at = now() where username = ? and password_hash = ? and password_single_use`, returning `== 1`. It doesn't bump `token_version`. The compare-and-set means exactly one of two racing sign-ins wins.
   - New `setRole(username, role)`, which bumps `token_version`.
3. `auth/AuthProperties.kt`:
   - `singleUsePasswordDays: Long = 7`, with `require(in 1..365)`;
   - `fun singleUseExpiry(issuedAt: Instant)`;
   - in `application.yaml`, `ledger.auth.single-use-password-days: ${SINGLE_USE_PASSWORD_DAYS:7}`.
4. Tests:
   - `LedgerLoadTest` 9 → 11.
   - `ApiClient.USERS` adds `micah` and `nora`; the order is ian, aimee, matt, michelle, kristin, laurel, micah, nora, connor, kate, coop.
   - New `ledger-api/src/test/kotlin/kinderledger/api/MigrationV3Test.kt`:
     - set up: migrate to V2 (Flyway `target("2")`), seed kate with a pending 1.0 temporary password and ian with a changed one, then migrate to the latest;
     - test `V3 moves the adults to CONTRIBUTOR, adds micah and nora without passwords, and makes pending temporary passwords single-use`:
       - 7 CONTRIBUTOR and 0 READ_ALL; ian is ADMIN and the kids are READ_OWN;
       - micah and nora have a null hash;
       - kate is single-use with `issued_at` set; ian isn't single-use;
       - email and slack are false for everyone;
       - role 'BOSS' is rejected.

**Verify WP1:** `./gradlew :ledger-api:test --tests '*MigrationV3*' --tests '*LedgerLoadTest*'`

## WP2 — Single-use passwords (D-91, D-99)
5. `auth/AuthService.kt` takes `AuthProperties` and a `Clock` (real UTC time, never the ledger clock).
   - **`login`:**
     - after the bcrypt match, if the password is single-use and `now >= singleUseExpiry(issuedAt)`, throw `LoginFailedException`, with the same body as every other failure;
     - if it's single-use and `consumeSingleUse(username, hash)` returns false, throw `LoginFailedException`;
     - otherwise re-read the user and issue the token (`pwd_change` true via `must_change_password`).
   - **`changePassword(username, current: String?, new, pending: Boolean)`:**
     - `firstChange = pending && user.mustChangePassword && user.passwordHash == null`;
     - a first change runs only `PasswordPolicy.check(new)`, and the current password is ignored;
     - otherwise, as today: `current` is required and must match, and new != current;
     - then `setPassword(mustChange=false, singleUse=false, issuedAt=null)`, with the same audit as today.
   - **`setTemporaryPassword` → `issueSingleUsePassword`:** `setPassword(mustChange=true, singleUse=true, issuedAt=now)`, and audit `user_password_set` with `{"username","expiresAt"}`.
   - **`setRole(actor, username, role)`:**
     - target `ian` → `CannotChangeAdminRoleException` (422 `cannot-change-admin-role`);
     - a READ_OWN target, or a new role of ADMIN or READ_OWN → `InvalidRoleChangeException` (422 `invalid-role-change`);
     - only CONTRIBUTOR ↔ READ_ALL is allowed, and the same role is a no-op;
     - audit `user_role_changed`, with before and after `{"username","role"}`.
   - **`AdminBootstrap`:** applies `ADMIN_INITIAL_PASSWORD` when ian has no hash **or** his single-use password has expired, using `setPassword(mustChange=true, singleUse=true, issuedAt=now)`.
6. `web/AuthController.kt`:
   - `ChangePasswordRequest(currentPassword: String? = null, newPassword: String)`;
   - `pending = jwt.getClaimAsBoolean(TokenService.PWD_CHANGE) == true`.
   - The `POST /users/{u}/password {temporaryPassword}` endpoint and body stay as they are.
7. `web/Problems.kt`: handlers for the two new 422s.
8. A pwd_change token may call **only** `GET /api/v1/me` and `POST /api/v1/auth/password`, plus the public endpoints. Everything else, including `POST /expenses`, gives 403 `password-change-required`. This already holds today; just update the KDoc.
9. `ApiClient`: add `completeFirstSignIn(token, new)`, which sends only `newPassword`. `provisionAll` uses it.
10. `AuthTest`: rewrite `password rules and wrong current password are rejected`:
    - the rule checks run on the pending token, with no current password needed;
    - on the normal token, a wrong current password → 400 `invalid-password`, and the same password → 400.
11. New `ledger-api/src/test/kotlin/kinderledger/api/web/SingleUsePasswordTest.kt`, with one fresh context per test like `AuthTest`:
    - `a single-use password works for exactly one sign-in`: the hash is null in the database, and the second login gets 401 with a body identical to an unknown user's.
    - `the pending token reaches only me and the password change`.
    - `the first change needs no current password and ends single-use`: the new password works twice.
    - `an expired single-use password fails`: set issued_at to now − (7 days + 1 minute) → 401. With `single-use-password-days=1`, 23 h old → 200 and 25 h old → 401.
    - `a lost session needs a new password`: login → 401; after ian re-issues, login → 200; the old pending token → 401.
    - `two sign-ins racing on one single-use password let exactly one through` (CountDownLatch).
    - `ADMIN_INITIAL_PASSWORD is single-use and comes back on restart only while ian has none`.
    - `an expired ADMIN_INITIAL_PASSWORD is renewed at the next start`.

**Verify WP2:** `./gradlew :ledger-api:test --tests '*SingleUse*' --tests '*AuthTest*'`

## WP3 — Expenses, role PATCH, access rules
12. New `web/RequestParsing.kt`: move `owner()`, `type()` and `money()` out of `AdminController` as `internal fun parseOwner`, `parseType` and `parseMoney`, with no change in behaviour.
13. New `web/ExpenseController.kt`:
    - `ExpenseRequest(owner, date: LocalDate, description, amount: String, acknowledgeNegativeBalance = false)`;
    - `POST /api/v1/expenses` returns 201 with a `WriteView`, via `transactions.create(actor, owner, SPENDING, date, description, amount, WITHDRAWAL, ack)`.

    This keeps the D-71 sign rule, the future-date refusal, the description rules and the D-51 422 `negative-balance` flow. The audit action stays `create`.
14. API `web/SecurityConfig.kt`, before the catch-alls:
    - `POST /api/v1/expenses` → `hasAnyRole(ADMIN, CONTRIBUTOR)`;
    - the GET rule adds CONTRIBUTOR.

    PATCH and void stay admin-only.
15. `AdminController`:
    - `UserPatchRequest(enabled: Boolean? = null, role: String? = null)`: both null → 400; an unknown role → 400 `validation`; role is applied before enabled.
    - `UserAdminView` gains `passwordStatus` (`none` | `single-use` | `expired` | `used` | `set`) and `singleUseExpiresAt: Instant?`. `used` means the hash is null and single-use is set: signed in, change pending. `hasPassword` and `mustChangePassword` stay. Use one `UserAdminView.of(u, props, now)` factory.
16. `AccessMatrixTest`:
    - **11 users:** in `@BeforeAll`, ian PATCHes aimee to READ_ALL and re-logs her in, so one READ_ALL user is still tested.
    - **Helper** `contributorOrAdmin`.
    - **New cases:**
      - `POST expenses` with the bad body `{"amount":"1.00"}`, which returns 400, so the fixture stays clean;
      - `PATCH a user's role` → `adminNotFound`.
    - **New parameterized test `pending password change x endpoint`:** a minted `pwd_change` token for nora. `GET me` → 200; everything else → 403 `password-change-required`.
    - **Rename** the read-all test to `read-all and contributor users see every child`, using aimee and micah.
17. New `ledger-api/src/test/kotlin/kinderledger/api/web/ExpenseApiTest.kt`, keeping `AdminApiTest`'s parity `@AfterEach`:
    - `a contributor's expense is a Spending withdrawal with their name in the audit and the commit`:
      - the response has `amount=-12.34`, spending, withdrawal;
      - the audit username is micah;
      - the commit message is `create <id> by micah: Expense (art supplies) -12.34`, with author micah.
    - `expenses are validated like admin entries (D-71)`: each of these gives 400:
      - amount -5.00, 0.00 or 5;
      - a future date;
      - a blank description, 201 characters, or a newline;
      - owner `nobody`.
    - `an expense below $0 needs confirming (D-51, D-90)`: without the ack it's 422 and nothing is written; with the ack it's 201.
    - `contributors can't edit or void, not even their own expense (D-89)`: PATCH, void, POST /transactions and POST /adjustments all give 403. ian's void gives 200.
    - `kids can't add expenses, ian can`.
18. `AdminApiTest`:
    - update the users list test: 11 users, the new order, and the new fields;
    - new `role changes only between CONTRIBUTOR and READ_ALL, never for ian or kids, and sign the user out`;
    - new `the users list shows single-use status and expiry`: none → single-use (expiry = issued + 7 days, ±1 min) → used → set, plus expired.

**Verify WP3:** `./gradlew :ledger-api:test --tests '*AccessMatrix*' --tests '*ExpenseApi*' --tests '*AdminApi*'`

## WP4 — OpenAPI snapshot (D-73) and UI contract stubs (D-75)
19. Regenerate the snapshot. Check `OpenApiSnapshotTest` for the update switch first. The diff must contain only:
    - `POST /api/v1/expenses` and `ExpenseRequest`;
    - `UserPatchRequest.role`;
    - `UserAdminView.passwordStatus` and `singleUseExpiresAt`;
    - `ChangePasswordRequest.currentPassword` no longer required.
20. `ledger-ui/src/test/resources/stubs/`:
    - update `users.json`: the new fields, CONTRIBUTOR roles, and one READ_ALL user;
    - new `user-michelle-read-all.json`;
    - new `write-result-expense.json`;
    - add both to the `StubContractTest` `@CsvSource`.

**Verify WP4:** `./gradlew :ledger-api:test --tests '*OpenApiSnapshot*' :ledger-ui:test --tests '*StubContract*'`

## WP5 — UI
21. `ui/security/SessionUser.kt`: `CONTRIBUTOR` and `canAddExpense`. `PageContext.canAddExpense`.
22. UI `SecurityConfig`: `/expenses/**` → `hasAnyRole(ADMIN, CONTRIBUTOR)`.
23. `ui/api/ApiModels.kt`: `AdminUser` gains the 2 fields; add `CreateExpense`.
24. `ui/api/LedgerApiClient.kt`:
    - `createExpense`;
    - `setRole(u, role)`, a PATCH of `{"role":…}`;
    - `changePassword(current: String?, new)` omits `currentPassword` when it's null.
25. New `ui/web/ExpenseController.kt`:
    - **`GET /expenses/new?owner=`:** the child options, the date defaulting to `balances().asOf`, and the owner preselected.
    - **`POST /expenses`:** via `Forms.submit`. On success it shows "Expense posted." and clears the description and amount. It renders `expenseNew` / `fragments/expenseForm`.
26. Templates:
    - **`jte/expenseNew.kte`:** "Add expense" — "Spending withdrawal for a child. Only ian can change or void it."
    - **`jte/fragments/expenseForm.kte`:**
      - `<section id="expense-form">`, with fields child, date, amount (placeholder 12.50) and description (placeholder `Expense (store)`);
      - an "Add expense" button;
      - the `confirmNegative` panel.
27. Links:
    - nav: `Add expense` when `ctx.canAddExpense`;
    - dashboard card footer: `/expenses/new?owner=<child>`;
    - ledger page: under the h1, keeping the owner filter.
28. `password.kte` and `AuthPagesController`:
    - when `mustChangePassword`, there's no current-password field;
    - the text reads: "Your single-use password has been used. Choose your own now; if you leave without saving, ask ian for a new one.";
    - `currentPassword` becomes optional;
    - the login error adds: "A single-use password works for one sign-in and expires; ask ian for a new one."
29. Admin users page (`fragments/usersTable.kte`, `AdminPagesController`):
    - **Role column:** a select for CONTRIBUTOR and READ_ALL rows, posting `POST /admin/users/{u}/role` (hx, target `#users`). The done message is "`{u}` is now `{role}`. They need to sign in again."
    - **Status column:** disabled, no password, single-use until `<date>`, expired, used (waiting for a new password), or active. Add `Fmt.instant`.
    - **Wording:** "Temporary password" → "Single-use password". The done message is "Single-use password set for `{u}`. It works once, until `<date>`."
30. Tests:
    - `UiTest.TestUser` adds MICAH (CONTRIBUTOR).
    - **PagesTest:**
      - Add expense appears for contributors and the admin, and not for read-only users and kids;
      - the users page shows the role, single-use status and expiry, with the role picker only for adults.
    - **New `ExpenseFlowTest`:**
      - the expense posts to the API (WireMock `equalToJson`);
      - below $0 → the confirm panel, then the resend with the ack;
      - read-only users and kids get 403;
      - the child is preselected from the link.
    - **WriteFlowTest:** `the admin can change a user's role`.
    - **AuthFlowTest:**
      - the forced change sends only `{"newPassword":…}`;
      - a normal change still asks for the current password.

**Verify WP5:** `./gradlew :ledger-ui:test`

## WP6 — E2E, smoke, docs
31. `AcceptanceTest.kt`:
    - **`firstSignIn`:** there's no current-password field.
    - **Scenario 7:**
      - ian first sets aimee to READ_ALL on `/admin/users`;
      - the issue messages match WP5 item 29;
      - aimee has no "Add expense", and `/expenses/new` → 403.
    - **New `@Order(9) 9 micah (CONTRIBUTOR) - first sign-in, an expense for Coop, ian sees it with micah's name`:**
      1. ian issues `micah-single-use`, and `#user-micah` shows "single-use until".
      2. micah signs in for the first time. A second session with the same password stays on `/login?error`.
      3. micah follows Coop's card "Add expense" (child preselected) and posts "Expense (E2E art supplies)" 12.34. The status shows "Expense posted.", and the balance drops by 12.34.
      4. micah opens the row and sees no edit or void form.
      5. ian sees the row at the top of Coop's Spending ledger. The history shows `micah` and `create`, and the status page shows `by micah: Expense (E2E art supplies) -12.34`.
32. `ops/smoke.sh`:
    - 9 → 11 users;
    - after connor's login: `expect 401 "connor's single-use password works once" POST /auth/login …` with the same password.
33. Config and docs:
    - compose api env: `SINGLE_USE_PASSWORD_DAYS: ${SINGLE_USE_PASSWORD_DAYS:-7}`;
    - `.env.example`: `# SINGLE_USE_PASSWORD_DAYS=7`;
    - README "First sign-in and users": single-use and expiry, the role table, the sign-out on a role change, and the config row. Also tell the reader to blank `ADMIN_INITIAL_PASSWORD` after go-live;
    - `context/kinder-ledger-requirements.md`: the users & access table.

**Verify WP6:** `ops/smoke.sh`, then `./gradlew :e2e:test`

## Local gate
```
./gradlew check
ops/smoke.sh
ops/build-images.sh 1.1.0-local && E2E_IMAGES=1.1.0-local ./gradlew :e2e:test     # scenarios 1–9
cmp ops/backup.sh ledger-backup/backup.sh
git diff v1.1/phase-1 -- '**/openapi*'                                            # only the WP4 changes
docker ps --format '{{.Names}} {{.Ports}}' | grep '^kinder-ledger-'               # live stack untouched
```

## Design choices (record as D-111 onward after the gate)
1. A first change from a pwd_change token needs no current password, because the hash is already gone.
2. The single-use hash is cleared with a compare-and-set, without bumping the token version. Of racing sign-ins, exactly one wins.
3. The single-use flags stay after the password is used ("used, waiting") and are cleared on the user's own change.
4. Expiry is checked at sign-in against real time; an expired password gets the generic 401.
5. `ADMIN_INITIAL_PASSWORD` is re-applied at start when ian has no hash or an expired single-use one. The README says to blank it after go-live.
6. At V3, pending 1.0 temporary passwords become single-use, with 7 days from the upgrade.
7. Role changes are only CONTRIBUTOR ↔ READ_ALL; there's never a second admin. A role change bumps `token_version`.
8. API names are kept (`temporaryPassword`); only the UI says "single-use".
9. An expense uses the `create` audit action and the usual commit format.
10. ian can use Add expense too.
11. Using a single-use password isn't audited; issuing and changing are.
12. E2E demotes aimee to READ_ALL, so the role is still exercised.
13. Default, owner may revisit: a user may choose the same string ian issued (nothing is left to compare against).

## Deferred to Phase 4 (owner decision needed then)
- The users backup CSV doesn't carry `email`, `email_enabled` or `slack_enabled`. Phase 4 must extend `ledger-backup/{backup,restore}.sh`, which ends the byte-identical rule with `ops/backup.sh`.

## H — Owner handoff
- **H-1:** tag `v1.1.0-rc.2`, and upgrade the server (`KL_VERSION=1.1.0-rc.2`, `pull`, `up -d --wait`). V3 runs on start.
- **H-2:** check that the Users page shows 7 CONTRIBUTORs, micah and nora with "no password", and unchanged balances and counts.
- **H-3:** issue single-use passwords to micah and nora. They sign in on their own devices (gate).
