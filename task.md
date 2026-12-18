# CareerPilot AI: development log

What is built, how it was tested, and what is still open. Newest day first.

- To run the project, see the [README](README.md).
- For the next tasks, see [plan.md](plan.md).
- For the design, see the [amendment](docs/spec/CareerPilot_v1.1_Amendment.md) ("A" below). For tables and columns, the [schema](docs/spec/sql/v1.1_reference_schema.sql) wins.

## Status on 18 December 2026

**Now:** Day 8 of 70 is done. The backend saves the candidate's whole profile: the details, the eligibility answers, and the skills, projects, jobs, education and certifications, each for the signed-in user only. Every change adds a version of the profile, with a copy of all of it. Week 1 has the tag `week-1`. Five small steps in the Supabase and Clerk dashboards are still open (Day 7).

| Part | State | Where |
|---|---|---|
| Design | Ready. A 14 lists the open decisions | `docs/spec` |
| Database schema | Revision 3, 48 tables in six Flyway migrations. They run on Supabase (PostgreSQL 17.12) | `docs/spec/sql`, `services/backend/src/main/resources/db/migration` |
| Schema tests | 171 passed, 0 failed | `docs/spec/sql/schema-check` |
| Backend | Accepts Clerk sign-ins, gets the email of each new user from Clerk's API, creates their workspace, and answers `/me` and `/workspaces/current`. Saves the candidate's profile, eligibility answers and five sections, with a new version of the profile on every change. Tests prove that users cannot see each other's data. 405 tests passed | `services/backend` |
| Website | Landing page, sign-up, sign-in, sign-out and a dashboard with the email and plan. 8 browser tests passed, one of them with two accounts that try to open each other's data | `apps/web` |
| Sign-in (Clerk) | Development application with email verification. The live one comes on Day 64 | Clerk dashboard, `apps/web/.env.local`, `services/backend/.env` |
| CI | GitHub Actions on every push and pull request: the backend's build and tests, the schema tests, and the website's lint, type check and build. All pass on GitHub | `.github/workflows/checks.yml`, the Actions tab on GitHub |
| GitHub | Pushed up to Day 8. Week 1 has the tag `week-1`. The repository is public | [workanand28/CareerPilot](https://github.com/workanand28/CareerPilot) |

**Next:** Day 9, the profile pages: an onboarding step for each part of the profile, honest forms, and a page to view and edit everything.

---

## Log

<!-- Paste new entries directly below this line. -->

### Day 8: Profile backend (18 December 2026)

**Done**

- [x] **Build the profile endpoints** in `services/backend/src/main/java/com/careerpilot/candidate`
  - [x] `GET /api/v1/candidate/profile`: the candidate's own profile, or `PROFILE_NOT_FOUND` (404) before it is created
  - [x] `POST /api/v1/candidate/profile`: creates it, with 201 and a `Location` header. Only `fullName` is needed. A second profile is refused with `PROFILE_EXISTS` (409), also when many requests arrive at once
  - [x] `PUT /api/v1/candidate/profile`: replaces the details (name, contact email, phone, headline, summary, country and city). 404 before the profile exists
  - [x] `PUT /api/v1/candidate/eligibility`: the countries where the candidate may work, whether they need a visa sponsor, whether and where they would move, and their time zones. It is saved in `candidate_profiles.work_authorization` in the shape of A 5.3, and the server sets `confirmedAt`. The answer is the whole profile
  - [x] The workspace always comes from the sign-in token (A 3). Ids in the headers, the address or the body are ignored. So are the fields that the candidate cannot type: `experienceMonths`, `version`, `confirmedAt` and the dates
  - [x] Text is tidied before it is saved: spaces at the ends are removed, an empty field becomes "not given", country codes become capitals, and a repeated country or city is kept once
  - [x] Wrong input gets `INVALID_REQUEST` (400) with the field, such as `relocation.cities[0]`, and changes nothing. New checks `@CountryCode` and `@TimeZoneId` in `common/validation`, and `ApiException.invalidField` for a rule that needs two fields
- [x] **Build the sections**, each with the same four endpoints: `GET` and `POST /api/v1/candidate/<section>`, and `PUT` and `DELETE /api/v1/candidate/<section>/{id}`
  - [x] Skills (`/skills`) and projects (`/projects`)
  - [x] Experience (`/experiences`), education (`/education`) and certifications (`/certifications`)
  - [x] `POST` answers 201 with the new row, `PUT` replaces the row, and `DELETE` answers 204. An id that is not in the candidate's profile gets `PROFILE_ITEM_NOT_FOUND` (404). Before the profile exists, every address gets `PROFILE_NOT_FOUND` (404)
  - [x] What the candidate types is saved with `origin = USER` and `fact_status = CONFIRMED`. A fact read from a resume stays `EXTRACTED` until the candidate changes it. Then it is `CONFIRMED` and keeps `origin = RESUME`
  - [x] Checks: an end date is not before its start date (new check `@DatesInOrder`), a project's address starts with `http://` or `https://`, the employment type is one of the five in the schema, a certification is not dated in the future, and a skill's years have at most one decimal
  - [x] A skill is saved once: "Java" and "java" are the same skill. A second one gets `SKILL_EXISTS` (409)
  - [x] Each section has a limit: 100 skills, 30 projects, 30 jobs, 20 schools and degrees, and 30 certifications. One more gets `SECTION_FULL` (409)
  - [x] `experienceMonths` is counted from the confirmed jobs: once where jobs overlap, until today for a job with no end date, in whole months. Projects never count (A 9.2)
  - [x] One generic `SectionService` and `SectionController` serve all five. Each section is described once in `Sections`: its table, columns, sort order and limit
- [x] **Keep the history** in `ProfileHistory`
  - [x] A new profile is version 1. Every change to the details, the eligibility answers or a section raises `profile_version` by one and sets `updated_at`
  - [x] In the same transaction, a copy of the whole profile and its five sections is saved in `candidate_profile_versions`, with the user who made the change
  - [x] A save that changes nothing, such as a second click on "Save", adds no version. A refused change adds none either
  - [x] Each change locks the profile row, so changes that arrive together get one version each, with no gaps
- [x] **Test it** in `ProfileIsolationTests`. Anna has a profile with a row in every section. Ben sends Anna's ids in the headers, the address and the body
  - [x] Without a profile, Ben gets `PROFILE_NOT_FOUND` at every address
  - [x] With a profile, Ben's lists hold only Ben's rows, Anna's rows get `PROFILE_ITEM_NOT_FOUND`, and what Ben adds goes into Ben's profile
  - [x] Afterwards Anna's profile, sections, versions and last copy are as they were, and Ben's changes are only in Ben's history
  - [x] `ProfileTests` already proves the same for the details and the eligibility answers

**Tested**

- `ProfileTests` 40, `ProfileHistoryTests` 7, `SectionTests` 88 and `ProfileIsolationTests` 3: all passed.
- The whole backend (`mvn -o verify`): 405 passed, the 267 from Week 1 and 138 new. `SignInTests` finds the 20 new section addresses by itself and refuses wrong tokens there.
- Break-it check, part 1, the profile endpoints: the code was broken in five ways, one at a time, and the tests caught each one.
  - Without `ON CONFLICT`: `aSecondProfileIsRefused` and `manyCreatesAtOnceMakeOneProfile` failed
  - `updated_at` not set by an update: `anUpdateReplacesTheDetails` failed
  - Cities allowed when the candidate will not move: `wrongAnswersAreRefusedAndChangeNothing` failed
  - The workspace taken from `?workspaceId=` in the address: `aUserCannotReadOrChangeTheProfileOfAnotherUser` failed
  - The city not tidied: `whatTheCandidateTypedIsTidied` failed
- Break-it check, part 2, the history and the sections: eleven breaks, each caught.
  - The profile not locked during a change: `theSameSkillAddedManyTimesAtOnceIsSavedOnce` failed
  - A version for every save, even one with no change: 7 tests failed
  - No version 1 for a new profile: 15 tests failed
  - Extracted jobs counted in `experienceMonths`: `aFactFromAResumeIsConfirmedWhenTheCandidateChangesIt` failed
  - `experienceMonths` not counted: 3 tests failed
  - The last day of each job left out: 2 tests failed
  - The sections left out of the copy: 44 tests failed
  - The duplicate check for skills not ignoring case: `aSkillIsSavedOnce` failed
  - A change that does not confirm a fact from a resume: `aFactFromAResumeIsConfirmedWhenTheCandidateChangesIt` failed
  - One row over the limit allowed: `aSectionIsFullAtItsLimit` failed
  - The date error without its field: `wrongInputIsRefusedAndChangesNothing` failed
- Break-it check, part 3, the "wrong user" test. A leak needs the backend and the database broken at once, because each alone keeps Anna's rows safe.
  - The workspace taken from the header `X-Workspace-Id`: all 3 tests failed
  - No row-level security on `candidate_skills`, and the list not limited to the profile: caught
  - No row-level security on `candidate_skills`, and a change not limited to the profile: caught
  - The list not limited to the profile, with row-level security still on: the test passed, because the database still hid Anna's rows. This is the second layer doing its job
- The schema tests were not run again: no SQL changed today.
- [Run on GitHub](https://github.com/workanand28/CareerPilot/actions/runs/50295242670) after the push: all three checks passed on Ubuntu 24.04. Backend 36 seconds, schema tests 19 seconds, website 38 seconds.

**Good to know**

- Every change to the profile or a section must go through `ProfileHistory.change`, inside `tenant.run`. It locks the profile, makes the change, counts the months and saves the copy. A change made around it has no version, which A 9.2 forbids.
- `PUT` replaces everything, for the details and for a section's row: a field that is left out is saved as "not given". The website must send the whole form.
- `updated_at` has no trigger in the database. `ProfileHistory` sets it with each new version, so it changes only when a fact changes.
- A copy holds the database's rows, with their column names, not the API's answers. So it keeps every column, `origin` and `fact_status` included.
- Saving the same eligibility answers again adds a version, because `confirmedAt` is the time of the last save.
- `experienceMonths` counts only confirmed jobs, because matching uses confirmed facts only (A 9.1). All five employment types count, internships included. For a job with no end date, the number is counted at each change of the profile, so it can be behind until the next change.
- `eligibility` is `null` until the candidate answers. An empty list of countries is an answer too. `relocation.cities` must be empty when `willing` is false. When `willing` is true, an empty list means any city.
- Dates are whole dates, such as `2024-01-31`. When a resume gives only a month, the website can send the first day of it.
- `proficiency` is free text of up to 50 characters, because neither design document lists levels.
- The lists are sorted: skills by name; projects and jobs with current ones first, then newest first; education by graduation year; certifications newest first.
- A `MEMBER` of the workspace can change the profile, as the `OWNER` can. Today every workspace has only its owner.

**Still open**

- [ ] `GET /candidate/profile/versions` (A 10) has no day in plan.md. Add it when a page needs the history
- [ ] Decide whether internships count towards `experienceMonths`. Today every type of job counts, and neither design document says otherwise

**Rules check**

- [x] Finished and tested before the next task. The history came before the sections, so each section saved versions from its first line. Each task has its own commit
- [x] No password, key or real resume in Git: the tests use made-up people and companies, with `example.com` addresses
- [x] Every new table, page and endpoint has a "wrong user" test: `ProfileTests` for the details and eligibility, `ProfileIsolationTests` for the sections and the history
- [x] Code and amendment agree: every change adds a version (A 9.2), months count jobs only (A 9.2), and the workspace comes from the token (A 3)
- [x] Work committed

### Day 7: Week 1 check (18 December 2026)

**Done**

- [x] **Two test accounts try to open each other's data** in `apps/web/tests/two-accounts.spec.ts`
  - [x] Anna and Ben sign in, each in a browser of their own, and try it in both directions
  - [x] 11 tries at the backend with the other account's ids: in the headers `X-User-Id` and `X-Workspace-Id`, in the address (`userId`, `workspaceId`, `id` and others), at `/users/{id}`, `/workspaces/{id}` and `/workspaces/{id}/members`, and with `PUT`, `PATCH` and `DELETE`. No answer holds the other account's email or ids, and an answer that succeeds holds the account's own data
  - [x] The dashboard, opened with the other account's ids in its address, shows only the account's own email
  - [x] Afterwards, the other account's data is the same as before
- [x] **The same test against Supabase:** with `TEST_DATABASE=supabase`, the browser tests start the backend with the database in `services/backend/.env`. Without it, they still use a temporary database
- [x] **Left from Days 1–6**
  - [x] Two-step login is on for GitHub, Supabase and Clerk (Day 1, confirmed by the project owner)
  - [x] The database stays in Tokyo (Day 3)
  - [ ] Five steps need the project owner's accounts. See "Still open"
- [x] **README** rewritten for a new person: what to install, a first run in eight steps from `git clone` to the dashboard, how to run each part and its tests, how to set up Supabase, and how to add a page, an endpoint or a table
- [x] **Tag** `week-1` on the commit with this entry

**Tested**

- Two-accounts test with the temporary database: 2 passed (the setup and the test) in 1.3 minutes.
- The same test against Supabase, with `TEST_DATABASE=supabase`: 2 passed in 2.4 minutes.
- All browser tests: 8 passed.
- The website's lint and type check: no errors.
- The first run failed in the test, not in the backend. The page's HTML held the other account's ids, because Next.js copies the page's address into the page data, and the test had typed those ids into the address. All 11 tries at the backend had passed. Now the test looks for the email in the whole HTML, and for the ids in the text that the page shows.
- The second run failed with "Clerk gave no token": Clerk was still loading in the new page. The test now waits for Clerk before it asks for a token.
- Each direction first reads the account's own data and checks that its ids are there. So the check would see the other account's data if an answer held it.
- A second reader checked the README against the code: the commands, the settings and the file names. One sentence about the database test was corrected.

**Good to know**

- Next.js copies the page's address into the HTML. A test that types another account's id into the address finds that id in the HTML, even when the page shows nothing of that account. Look for ids in the text that the page shows.
- In a browser test, wait for `clerk.loaded` on a new page before reading a token.
- `TEST_DATABASE=supabase` saves Anna and Ben, with their workspaces, in the Supabase database. They are made-up users, as in Clerk. Use it only to check the real setup.
- The backend has no `/users/{id}` or `/workspaces/{id}` yet, so it refuses those tries. If such endpoints come, this test already tries them with the other account's id.

**Still open**

- [ ] Check in the Supabase dashboard that `cp` is not an exposed schema (Day 3)
- [ ] Copy the passwords of `cp_app` and `cp_system` from `.env` to the password manager (Day 3)
- [ ] Sign up once with a real email address (Day 4)
- [ ] Try sign-in with Google, LinkedIn and X, or turn off the ones you do not want (Day 4)
- [ ] Delete the made-up user `careerpilot-day4+clerk_test@example.com` in the Clerk dashboard when you no longer need it (Day 4)
- [ ] Optional: run the browser tests on GitHub too. They need the Clerk keys as GitHub secrets (Day 6)

**Rules check**

- [ ] Finished and tested before the next task: all code is. The five steps above need the project owner's accounts. None of them blocks Week 2
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test: no new table, page or endpoint today. The new test is itself a "wrong user" test
- [x] Code and amendment agree
- [x] Work committed, and tagged `week-1`

### Day 6: Prove that users are isolated (18 December 2026)

**Done**

- [x] **Database tests** in `services/backend/src/test/java/com/careerpilot/database`
  - [x] They have used a temporary PostgreSQL since Day 3 (`TestDatabase`): zonky `embedded-postgres` 2.1.0 with PostgreSQL 17.12.0, the same as the schema tests. Docker and a local PostgreSQL are not needed
  - [x] New test `DatabaseTests.theTestsUseTheSameEmbeddedPostgresAsTheSchemaTests`: the PostgreSQL parts and versions in `services/backend/pom.xml` and `docs/spec/sql/schema-check/pom.xml` must be the same, and the running test server must be that version
- [x] **Isolation tests** in `database/IsolationTests`, through the application's own connections (`cp_app`) and `TenantTransaction`
  - [x] Two users, Anna and Ben, get a row in every table and view with user data: 37 tables and 2 views
  - [x] User A cannot read or change user B's data. For each table, Ben sees none of Anna's rows, and cannot update, delete, add a row to Anna's data, or move his own row to her. Anna's rows are unchanged afterwards
  - [x] With no tenant context, no rows come back, outside a transaction and in a transaction without the helper. Nothing can be updated or deleted
  - [x] A reused database connection does not keep the last user's context: after a finished transaction, after an exception and after an SQL error. Ben then sees only his own data on the connection that Anna used
  - [x] A guard: a new table with `workspace_id` fails until it has rows in `SEED`. A new table without `workspace_id` that the application can read fails until it is named in `SHARED`, with the reason
- [x] **Expired or fake tokens** in `security/SignInTests`
  - [x] 16 bad tokens are refused with 401 at every address of the API, not only at `/me`. The addresses come from the controllers, so a new endpoint is checked too
  - [x] New bad tokens: empty, without an expiry, without a user, and with a blank user
  - [x] A refused token creates no account and does not ask Clerk
  - [x] A good token counts only in the `Authorization` header: not in the address, not in Clerk's cookie `__session`, not as `Basic`
- [x] **Fixed in `ClerkTokenValidator`:** a token without an expiry was accepted, a token without a user got 500, and a token with a blank user was accepted and created an account for the user " ". Now all three get 401. Clerk sets both claims, so a real token was never affected
- [x] **Checks on GitHub** in `.github/workflows/checks.yml`, on every push and pull request
  - [x] Backend build and tests with Java 21, and the schema tests. Both use the backend's Maven wrapper
  - [x] Website: install, lint, type check and build, with the Node.js version in `.node-version`
  - [x] No secrets are needed. The jobs can only read the repository, and each action is pinned to the commit of its release
  - [x] The run's page shows how many tests ran. The check fails if no backend test ran, or if no schema test passed

**Tested**

- `mvn verify`: 267 passed, 0 failed (106 before Day 6, plus 1 database test, 154 isolation tests and 6 sign-in tests).
- Schema tests: `passed=171 failed=0`.
- Broke it on purpose: with PostgreSQL 17.6.0 in the schema tests' `pom.xml`, the new test failed and named both versions.
- Both builds bring the same PostgreSQL 17.12.0 programs for Windows, Linux (also Alpine) and macOS (Intel and Apple). Linux is what GitHub Actions needs.
- Isolation tests: 154 passed in about 18 seconds. 39 tables and views checked for reading as the wrong user, 37 tables for changes as the wrong user, the same 39 and 37 again with no tenant context, plus the guard and the reused connection.
- Sign-in tests: 31 passed, now with every bad token at every address.
- Broke the isolation on purpose, in four ways. The tests caught all four:
  - `cover_letters` open to every user, and `daily_reports` without row security: Ben saw Anna's rows, no context showed both, and Ben's update changed Anna's row.
  - `job_imports` checked only on reading: Ben's copy of Anna's row passed the row rules and was stopped only by the duplicate key.
  - `TenantTransaction` with `set_config(..., false)`: the reused connection still had Anna's workspace and user, and showed her profile.
- Before the fix, the new tokens without an expiry and with a blank user were accepted (200), and the one without a user got 500.
- Before the push, a fresh copy of the repository, without any `.env` file, ran the same commands as GitHub. All passed: 267 backend tests, `passed=171 failed=0`, and the website's lint, type check and build.
- [First run on GitHub](https://github.com/workanand28/CareerPilot/actions/runs/50279273585): all three checks passed on Ubuntu 24.04. Backend 35 seconds, schema tests 16 seconds, website 44 seconds.
- The new step that counts the tests: 267 with the backend's reports, and a failure with no reports or with `failed=1`.

**Good to know**

- To change the version of PostgreSQL for the tests, change both `pom.xml` files. The backend's test fails until they match.
- The JDBC driver is not part of this check. The backend uses the one Spring Boot chooses (42.7.14), the schema tests 42.7.15.
- A new table with user data: add `workspace_id` and its row rules, then add rows for it to `SEED` in `IsolationTests`. The seed writes as the administrator of the test server, without triggers, because the business rules are the schema tests' job.
- Ben cannot add a submission attempt to Anna's application, but the refusal comes from the trigger of `application_attempts` ("submission blocked", `CPS03`), before the row rules. The test accepts this one exception.
- The database logs each refusal as `ERROR` during the tests. That is expected.
- GitHub runs the tests on Linux with Java 21. This computer uses Windows with Java 26. A problem with only one of them shows up only there.
- The browser tests do not run on GitHub. They need the Clerk keys as GitHub secrets, a browser, and they create users in the Clerk development application. Add them later if wanted.
- `npm ci` warns that `eslint-plugin-import` (from `eslint-config-next`) expects ESLint 9. The install works. It goes away when `eslint-config-next` updates it.
- To update a pinned action, see the comment at the top of `checks.yml`.

**Still open**

- Nothing from Day 6.

**Rules check**

- [x] Finished and tested before the next task
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test: no new table, page or endpoint today
- [x] Code and amendment agree
- [x] Work committed

### Day 5: Connect the website to the backend (13 and 15 December 2026)

**Done**

- [x] **Clerk tokens** in `security`
  - [x] Spring checks the signature, the issuer and the expiry. `ClerkTokenValidator` checks the website (`azp`) and refuses a sign-in that is not complete
  - [x] Only the addresses in `WEBSITE_ORIGINS` may call the backend from a browser (CORS). The live service does not start without this setting
  - [x] While Clerk does not answer, the backend answers 503 `SERVICE_UNAVAILABLE`
- [x] **The user and the workspace** in `identity/IdentityService`
  - [x] `cp.lookup_identity` finds the user. `cp.bootstrap_identity` creates a new one, and saves a changed email
  - [x] `SignedInUserConverter` runs this for every request with a token. A user or workspace that is not active gets 403 `ACCOUNT_NOT_ACTIVE` at every address
- [x] **Tenant context:** `identity/TenantTransaction` is the one helper for user data
- [x] **Endpoints:** `GET /api/v1/me` and `GET /api/v1/workspaces/current`
- [x] **Dashboard:** "Your account" shows the email and the plan. `lib/backend.ts` asks the backend, and `app/(dashboard)/error.tsx` has a "Try again" button
- [x] **Browser tests** for signed-in users in `tests/signed-in.spec.ts`. They start their own backend with a temporary database
- [x] **The email from Clerk's API** (15 December) in `identity/ClerkUsers`
  - [x] Clerk's tokens still had no email after the setting was saved in the Clerk dashboard, several times. So for a new user, the backend now asks `GET /v1/users/{id}` with `CLERK_SECRET_KEY`, and takes the primary address only if Clerk marks it verified
  - [x] If a token has the claim `email`, the backend still uses it, and saves a changed address. A known user is not looked up again
  - [x] Requests that arrive together for one new user ask Clerk once. If Clerk does not answer or asks us to wait (429), the backend answers 503 and creates nothing
  - [x] The backend does not start without a key that looks like `sk_test_...` or `sk_live_...`. No error message or log line shows the key

**Tested**

- `mvn verify`: 106 passed, 0 failed (88 on 13 December). `FakeClerk` signs the tokens, and the backend checks them like real ones. It also answers like Clerk's API.
- Bad tokens are refused: expired, from another Clerk application, for another website, signed with another key, not signed, and changed after signing.
- "Wrong user" tests: a user who sends the ids of another user still gets only their own data. In one browser, the next user sees nothing of the user before.
- Eight first requests at the same time create one workspace.
- Broke the code on purpose in 14 ways. The tests caught all 14.
- The email from Clerk's API (15 December), 21 tests in `EmailFromClerkTests`:
  - The primary address is used, not another one, and only if it is verified. A claim that is not an address, such as `{{user.mail}}`, is ignored.
  - Clerk answers 429, 500, 502 or 503, or the connection breaks: 503 and no account. Clerk refuses the key, does not know the user, or has no verified address: 500 and no account.
  - "Wrong user": Ben gets his own address, even when the request names Anna. Eight first requests at the same time ask Clerk once.
  - A wrong key is named in the log, but the key itself is not in the log or in the answer.
  - Broke the new code on purpose in 5 ways. The tests caught all 5.
- With real Clerk sign-ins and a temporary database:
  - 13 December: the three signed-in and three signed-out browser tests passed. The two test users were put into that database by hand, because the Clerk setting was missing. Without that step, the dashboard showed its error page, as expected.
  - 15 December: all 7 browser tests passed, with no users put in by hand. The tokens had no email, so the backend got both addresses from Clerk's API.
- On the built website: after an error, "Try again" works, and the browser gets no details of the error.
- `npm run lint`, `npm run typecheck` and `npm run build`: no errors. `npm audit`: 0 vulnerabilities.

**Good to know**

- A Clerk token has no email by default. The backend asks Clerk's API instead, with `CLERK_SECRET_KEY` in `services/backend/.env`. The live service needs the live secret key (Day 64).
- Without the claim `email`, a changed address in Clerk is not saved: the backend keeps the one from the first sign-in. Clerk's `user.updated` message could fix this when we receive Clerk's messages (Day 61).
- The backend remembers an active user for 30 seconds. A suspended or deleted account can work for that long.
- `TenantTransaction` refuses to start inside an open transaction, because that could change the user in the middle of the work. Start it once, at the outside.
- A token without `azp` is accepted, as Clerk's guide says. All real tokens we saw had it.
- A request from another website gets a short plain text with error 403, not our error format. Browsers do not show it to that website.
- `npm test` stops the backend by force, so one temporary PostgreSQL keeps running. The next start of a temporary database stops it, if it is older than 10 minutes.
- `npm test` creates two made-up users in Clerk, `careerpilot-anna+clerk_test@example.com` and `careerpilot-ben+clerk_test@example.com`. Keep them for the tests.

**Still open**

- [x] ~~Add the claim `email` in the Clerk dashboard~~ Not needed any more: the backend asks Clerk's API. `npm test` in `apps/web`: 7 passed
- [x] Sign up as a new user with the Supabase database and see the dashboard. This is the "Done when" of Day 5. Done on 15 December: `careerpilot-supabase-20261215+clerk_test@example.com` signed up on the sign-up page, with the backend on Supabase. The dashboard showed this email and the plan Free, and the backend logged no error
- [ ] Show a clear message when the account is not active. Today it is the general error page (Day 58, when an admin can suspend an account)

**Rules check**

- [x] Finished and tested before the next task. The message for an account that is not active waits for Day 58
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test: `AccountTests`, `EmailFromClerkTests`, `TenantTransactionTests` and `tests/signed-in.spec.ts`
- [x] Code and amendment agree: A 3 now says that the email comes from Clerk's API, and Appendix B why we check `azp` and not the audience
- [x] Work committed

### Day 4: Start the website (13 December 2026)

**Done**

- [x] **Next.js app** in `apps/web`
  - [x] Next.js 16.5, TypeScript, Tailwind CSS 4 and shadcn/ui
  - [x] The main colour and the other theme colours are in `app/globals.css`
- [x] **Clerk** (`@clerk/nextjs` 7)
  - [x] The keys are in `.env.local`, which Git ignores. `.env.example` lists the names
  - [x] Sign-up and sign-in pages in `app/(auth)`
  - [x] Email verification was already on in Clerk: a new user must enter a code from an email
- [x] **First pages**
  - [x] Landing page in `app/page.tsx`. Signed-in users see "Open your dashboard" instead of "Sign up"
  - [x] Dashboard in `app/(dashboard)` with a side menu and the account menu, which has "Sign out"
- [x] **Protection**, in two places
  - [x] `proxy.ts` sends signed-out visitors to the sign-in page. Only `/`, `/sign-in` and `/sign-up` are open
  - [x] Every dashboard page also calls `auth.protect()`. A lint rule from Clerk fails when a page forgets it
- [x] **Browser tests** for signed-out visitors in `tests/signed-out.spec.ts`, with Playwright
- [x] **Documents:** the README explains how to run the website and how to add a dashboard page
- [x] **Fixed after a check of Days 1–4**
  - [x] The side menu stays closed after a reload. The dashboard layout now reads the cookie that the menu saves
  - [x] `npm run typecheck` works on a fresh copy of the project. `npx tsc --noEmit` alone failed there, because Next.js had not made its types yet
  - [x] `CLERK_ISSUER` in the local backend `.env` was still the example value, so every token got error 500. A wrong token now gets 401
  - [x] The browser test of the sign-in page waits up to 30 seconds for Clerk's form. With 5 seconds it sometimes failed

**Tested**

- `npm test`: 3 passed, 0 failed. A signed-out visitor cannot open the dashboard and gets none of its content.
- `npm run lint`, `npx tsc --noEmit` and `npm run build`: no errors. `npm audit`: 0 vulnerabilities.
- Started the built website with `npm start`: `/overview` sent a signed-out visitor to the sign-in page there too.
- With one made-up user in a real browser: signed up, entered the email code, saw the dashboard, signed out and signed in again. The dashboard stayed closed before the code was entered.
- After sign-out, the "Back" button and a second open tab did not show the dashboard.
- Removed the redirect from `proxy.ts` for a moment: the page's own check still refused a signed-out visitor.
- Added a page without a check for a moment: `npm run lint` failed, as it should.
- Searched the files that go to the browser for the secret key: not found.
- Side menu, in a temporary copy with an open test page: it kept its state after a reload and after leaving the dashboard, and did not flash open while loading.

**Good to know**

- `next.config.ts` turns on Cache Components. Code that reads the user must be inside `<Suspense>`, or the build fails. For dashboard pages, `app/(dashboard)/loading.tsx` does this already.
- A layout does not run again for each page. Never rely on a layout alone to protect a page.
- shadcn/ui uses Base UI here: write `render={<Link … />}`, not `asChild`.
- Clerk's bot protection stops automated sign-ups. A test that signs up needs the package `@clerk/testing`.
- A password needs at least 15 characters. This is a setting in the Clerk dashboard.
- Clerk also offers sign-in with Google, LinkedIn and X. It uses Clerk's shared test accounts for this. The live website needs its own (Day 64).
- The browser tests use Microsoft Edge and the keys in `.env.local`. For the automatic checks on GitHub, add the keys as GitHub secrets, check the browser, and use `npm run typecheck` for the types (Day 6).
- Next.js writes `apps/web/AGENTS.md` when the website starts. It holds notes for AI coding tools. If you delete it, it comes back.
- The website starts, and lint passes, on Node.js 23.3 too. The project still uses version 26.

**Still open**

- [ ] Sign up once with a real email address. Only the made-up user was tested
- [ ] Try sign-in with Google, LinkedIn and X, or turn off the ones you do not want
- [ ] Delete the made-up user `careerpilot-day4+clerk_test@example.com` in the Clerk dashboard when you no longer need it
- [x] A browser test for signed-in users, with the side menu (written on Day 5)

**Rules check**

- [x] Finished and tested before the next task
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test: `tests/signed-out.spec.ts`. The dashboard holds no user data yet, so there is nothing another user could see
- [x] Code and amendment agree
- [x] Work committed

### Day 3: Create the database (12 December 2026, in progress)

**Done**

- [x] **Six Flyway migrations** in `src/main/resources/db/migration`
  - [x] Cut from PART 1 of the schema by a script, so the statements and their order are the same
  - [x] `beforeEachMigrate.sql` switches to `cp_owner`, so `cp_owner` owns all 48 tables
  - [x] All waiting migrations succeed together or not at all
- [x] **Connection** in `application.yml`
  - [x] Added Spring Data JPA, Flyway and the PostgreSQL driver
  - [x] The application signs in as `cp_app`. `database/DatabaseRoleCheck` stops it at startup if the role is any other
- [x] **Setup command** for a new database: `mvn -q test-compile exec:exec@database-setup`
  - [x] Runs PART 0, gives `cp_app` and `cp_system` strong passwords and saves them in `.env`
- [x] **Backend without an account:** `mvn spring-boot:test-run@local` starts it with a temporary PostgreSQL 17
- [x] **Supabase**
  - [x] Ran the setup command on the real project. `cp_app` and `cp_system` can sign in
  - [x] Started the backend with `mvn spring-boot:run`. It created the 48 tables

**Tested**

- `mvn verify`: 44 passed, 0 failed. New tests use a real PostgreSQL 17 and a migration user that is not a superuser, as on Supabase.
- Schema tests: `passed=171 failed=0` on the schema document, and again on the six migration files.
- A test compares the database from the migrations with the one from the schema document: columns, rules, functions, rights and first data. They are the same.
- "Wrong user" test through the application's own connection: one user cannot read or change the profile of another, and no user means no rows.
- Broke the code on purpose in 7 ways, such as one table without forced row security. The tests caught all 7.
- Ran the setup command and `mvn spring-boot:run` against a separate temporary database. A broken migration left no tables behind.
- On Supabase:
  - Compared the database with the schema document: nothing is missing, and `cp` holds nothing extra.
  - Ran the "wrong user" test as `cp_app`, inside a transaction that was undone. It passed and left no data behind.
  - Supabase's own web roles (`anon`, `authenticated`, `service_role`) have no rights on `cp`.
  - Started the backend a second time: health is `UP`, and no migration ran again.
- The 171 schema tests run only on a temporary database, because they save test data and need a superuser.

**Good to know**

- Do not replace `beforeEachMigrate.sql` with Flyway's `afterConnect` or `initSql`. Flyway resets the role after `afterConnect`, so the wrong role would own the tables, and `initSql` will be removed.
- Use port 5432 (session pooler). Port 6543 does not keep `SET ROLE`, so migrations are not safe there.
- If the start fails with `'url' must start with "jdbc"`, the file `.env` is missing or has no `DB_URL`.
- For a test of the whole backend, use `@BackendTest`. It starts the server and the temporary database.
- Health answers `DOWN` (503) when the database is lost.
- The Supabase project is in Tokyo. From India, one call takes about 200 ms, and Mumbai about 65 ms. The first start takes about 80 seconds, later ones about 17.
- To move to another region, create a new project there, change the three Supabase lines in `.env`, and run the setup command and the backend again. Data is not copied, so do it before the first real user.

**Still open**

- [ ] Check in the Supabase dashboard that `cp` is not an exposed schema. The list is only in the dashboard. On 18 December the database showed that `anon`, `authenticated` and `service_role` have no rights on `cp`, so it would show nothing even if it were exposed
- [ ] Copy the passwords of `cp_app` and `cp_system` from `.env` to the password manager
- [x] Decide if the database moves from Tokyo to Mumbai: it stays in Tokyo (decided on 18 December)
- [ ] Use `sslmode=verify-full` with the Supabase certificate on the live service (Day 64). `require` encrypts the connection but does not check who answers
- [ ] Turn Flyway off in the live service with `SPRING_FLYWAY_ENABLED=false`, so that only the pipeline knows the `postgres` password (Day 64)

**Rules check**

- [ ] Finished and tested before the next task: two small steps above are open
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test
- [x] Code and amendment agree
- [x] Work committed

### Day 2: Start the backend (12 December 2026)

**Done**

- [x] **Spring Boot project** in `services/backend`
  - [x] Spring Boot 4.2.0, Maven, Java 21, package `com.careerpilot`
  - [x] Web, Validation, Actuator, Security and OAuth2 Resource Server
- [x] **Settings**
  - [x] `application.yml` for every environment, `application-dev.yml` for your computer, `application-prod.yml` for the live service
  - [x] `CLERK_ISSUER` and `PORT` come from environment variables, or from `.env` in development
- [x] **Security** in `security/SecurityConfig`
  - [x] Only `/actuator/health` is open. Every other address answers 401 without a token
- [x] **Errors** in `common/error`
  - [x] Every error has the six fields of B 8.10
  - [x] `ErrorCode` holds the general codes. Add the codes of each feature there (Appendix A of the amendment)
- [x] **Trace ids** in `common/trace`
  - [x] Each request gets an id. It is in the error body, in the `X-Trace-Id` header and in the log

**Tested**

- `mvn verify`: 25 passed, 0 failed. The tests send real HTTP requests to a running server.
- Broke the code on purpose in 6 ways, such as opening every address. The tests caught all 6.
- Ran the application with the `dev` and `prod` settings. Health answered `UP` both times.

**Good to know**

- The packaged application does not start without `CLERK_ISSUER`. This is on purpose.
- Throw `ApiException` from a service to send a code and a message. The user sees the message.
- Spring Security 7 opens `/.well-known/oauth-protected-resource` by itself. `SecurityConfig` removes it, and a test checks this.
- While Clerk cannot be reached, a request with a token answers 500, not 401. Since Day 5 it answers 503.
- Tomcat refuses an address that is not valid HTTP, such as `/[`, before it reaches our code. The answer is a plain 400 page without our format.

**Still open**

- [x] Check real Clerk tokens (done on Day 5)

**Rules check**

- [x] Finished and tested before the next task. Day 1 waited for two-step login on the accounts until 18 December
- [x] No password, key or real resume in Git
- [x] Every new table, page and endpoint has a "wrong user" test: none needed, because health holds no user data
- [x] Code and amendment agree
- [x] Work committed

### Day 1: Set up the project (12 December 2026, finished on 18 December)

**Done**

- [x] **Development tools**
  - [x] Installed Node.js 26.15.0 LTS with `fnm` and pinned it in `.node-version`
  - [x] Checked Java 26.0.1, Maven 3.9.16 and Git 2.49.0
- [x] **Repository**
  - [x] Created the Git repository with the branch `main`
  - [x] Added a `.gitignore` for `.env*`, key files and build output. `.env.example` is allowed
  - [x] Created `apps/web` and `services/backend`
  - [x] Wrote the README
  - [x] Made the first commit
- [x] **Upload**
  - [x] Removed the confidential v1.0 blueprint from the Git history and added it to `.gitignore`
  - [x] Pushed `main` to the public GitHub repository

**Tested**

- Exported the staged files to an empty folder and ran the README command there: `passed=171 failed=0`.
- Searched every commit for keys, tokens, passwords and the blueprint before the push: none found.
- Cloned the public repository without signing in and ran the tests: `passed=171 failed=0`.

**Good to know**

- The repository is public. The v1.0 blueprint ("B" in the plan) is confidential and must never be committed. Ask the project owner for it.
- Since 18 December, the PowerShell profile (`Documents\WindowsPowerShell\Microsoft.PowerShell_profile.ps1`) loads `fnm`. New terminals start Node.js 26.15.0, and switch to the version in `.node-version` when you enter the project. Without the profile, Windows starts Node.js 23.3.0 from `C:\Program Files\nodejs`.

**Still open**

- [x] **Accounts:** GitHub, Supabase and Clerk exist
- [x] **Two-step login** on all three (confirmed on 18 December)
- [x] **Node.js 26 in new terminals** (18 December): `fnm` is in the PowerShell profile

### Before Day 1: Design, schema and plan (12 December 2026)

**Done**

- [x] **Schema revision 2: closed 14 gaps against the v1.0 blueprint** (A 12.1)
  - [x] Account deletion: `cp.purge_workspace` removes a workspace, and a late request cannot restore a deleted user's email
  - [x] Submission: `cp.submission_blockers` and two triggers check consent, permission, answers and the resume before an application is queued or sent
  - [x] Double submission: an application cannot be cancelled while a submission attempt is unresolved
  - [x] Billing: plans change only through `cp.apply_billing_event` and `cp.admin_set_workspace_plan`
  - [x] Resumes: a tailored resume becomes `READY` only when every claim is `SUPPORTED`, and an infected file cannot be parsed
  - [x] Operations: `cp.suspend_integration` and `cp.prune_operations`
- [x] **Schema revision 3: recommended jobs from the confirmed profile** (A 9.1 and A 12.2)
  - [x] Added `search_profiles.origin` (`USER` or `PROFILE`), with at most one `PROFILE` search per workspace
  - [x] Added the view `cp.recommended_jobs`, which respects tenant isolation
  - [x] Wrote 14 tests. The API and worker steps are designed but not built
- [x] **Documents**
  - [x] Wrote the amendment, including API changes (A 10), queues (A 8) and database error codes (Appendix A)
  - [x] Wrote the 70-day plan
  - [x] Corrected the Flyway split in the schema header: six migrations, in the same order as the file

**Tested**

- `passed=171 failed=0`, through the real `cp_app` and `cp_system` roles. Appendix C lists what the tests cover.
- Broke the recommendation rules on purpose in 12 ways. The tests caught all 12.
- Ran the schema as six separate parts: 171 passed. This was not done with Flyway itself.

**Still open**

- [x] Run the six migrations with Flyway (done on Day 3)
- [x] Run them on Supabase (done on Day 3)

### Earlier: First design (date not recorded)

- [x] v1.0 blueprint (confidential, not in this repository)
- [x] Schema revision 1 and its first tests

---

## Before you write code

**Database roles**

| Role | Used by | Rule |
|---|---|---|
| `cp_owner` | Flyway, through `SET ROLE` | Owns every object. A running service never uses it |
| `cp_app` | API and tenant workers | Sees only the workspace in context, plus shared data |
| `cp_system` | Discovery worker | Shared job data only. It cannot read candidate data |

Every transaction on tenant data first sets `app.workspace_id` and `app.user_id` with `set_config(..., true)` (A 3). Without them, tenant tables return no rows.

**What the database does not check, so the API must**

- The workspace is `ACTIVE`. `cp.lookup_identity` returns only the user's status (A 3).
- The caller is an admin, before a board fetch is queued (A 10).
- Answers are not edited after the application is queued (A 10).
- `updated_at` is set on every edit of a search profile (A 9.1).
- Each profile change raises `profile_version` and saves a snapshot, in one transaction (A 9.2).

---

## How to add a day

1. Copy the entry below to the top of the log and fill it in. List only finished, tested work under "Done".
2. Update the status table here and "What works today" in the [README](README.md), and tick the same tasks in [plan.md](plan.md).
3. Go through the rules check, then commit.

```markdown
### Day <number>: <title from plan.md> (<date>)

**Done**

- [x] **<task>**
  - [x] <subtask, with the file, endpoint or table it changed>

**Tested**

- <command, and its result>

**Good to know**

- <a problem and its fix, or a choice the next developer must know>

**Still open**

- [ ] <task, and the day it is planned for>

**Rules check**

- [ ] Finished and tested before the next task
- [ ] No password, key or real resume in Git
- [ ] Every new table, page and endpoint has a "wrong user" test
- [ ] Code and amendment agree
- [ ] Work committed
```
