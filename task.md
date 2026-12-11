# CareerPilot AI: development log

What is built, how it was tested, and what is still open. Newest day first.

- To run the project, see the [README](README.md).
- For the next tasks, see [plan.md](plan.md).
- For the design, see the [amendment](docs/spec/CareerPilot_v1.1_Amendment.md) ("A" below). For tables and columns, the [schema](docs/spec/sql/v1.1_reference_schema.sql) wins.

## Status on 12 December 2026

**Now:** Day 1 of 70, with 2 of 4 tasks finished. There is no application code yet.

| Part | State | Where |
|---|---|---|
| Design | Ready. A 14 lists the open decisions | `docs/spec` |
| Database schema | Revision 3, 48 tables. Tested on embedded PostgreSQL 17.12, not yet with Flyway or on Supabase | `docs/spec/sql` |
| Schema tests | 171 passed, 0 failed | `docs/spec/sql/schema-check` |
| Backend | Not started (Day 2) | `services/backend` |
| Website | Not started (Day 4) | `apps/web` |
| CI | Not started (Day 6) | |
| GitHub | **Not pushed.** The code exists on one computer only | `origin` is set to `github.com/workanand28/careerpilot` |

**Blocked:** the push. GitHub answers "Repository not found" for `origin`, so the private repository has to be created first. Day 2 starts after Day 1 is finished.

---

## Log

<!-- Paste new entries directly below this line. -->

### Day 1: Set up the project (12 December 2026, in progress)

**Done**

- [x] **Development tools**
  - [x] Installed Node.js 26.15.0 LTS with `fnm` and pinned it in `.node-version`
  - [x] Checked Java 26.0.1, Maven 3.9.16 and Git 2.49.0
- [x] **Repository**
  - [x] Created the Git repository with the branch `main`
  - [x] Added a `.gitignore` for `.env*`, key files and build output. `.env.example` is allowed
  - [x] Created `apps/web` and `services/backend`
  - [x] Wrote the README
  - [x] Made the first commit, `3a4eba8`

**Tested**

- Exported the staged files to an empty folder and ran the README command there: `passed=171 failed=0`.
- Searched the staged text files for keys, tokens and passwords: none found.

**Good to know**

- `apps/web` and `services/backend` each hold only a `.gitignore`. Do not add a `.gitkeep` or a README to `apps/web`: `create-next-app` refuses a folder that contains one.
- New terminals still start Node.js 23.3.0, because `fnm` is not in the PowerShell profile.

**Still open**

- [ ] **Accounts**
  - [ ] Supabase and Clerk
  - [ ] Two-step login on GitHub, Supabase and Clerk
- [ ] **Upload**
  - [ ] Create the private GitHub repository `careerpilot`, without any files
  - [ ] Push `main`, then check that the repository is not public
- [ ] **Node.js 26 in new terminals** (before Day 4)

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

- [ ] Run the six migrations with Flyway and on Supabase (Day 3)

### Earlier: First design (date not recorded)

- [x] v1.0 [blueprint](docs/spec/CareerPilot_v1.0_Blueprint.pdf)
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
2. Update the status table, and tick the same tasks in [plan.md](plan.md).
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
