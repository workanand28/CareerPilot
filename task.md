# CareerPilot AI: work done

This file records finished work. [plan.md](plan.md) says what to do next.

**How to use this file**

1. At the end of each working day, copy the empty entry from the bottom of this file.
2. Paste it at the top of the work log, so the newest day comes first.
3. Write only what is finished and tested. Put the rest under "Not finished".
4. Go through the rules check. The full rules are at the end of [plan.md](plan.md).
5. Update "Where I am now", and tick the same tasks in [plan.md](plan.md).
6. Commit.

## Where I am now

| | |
|---|---|
| Last updated | 12 December 2026 |
| Finished | Planning and design |
| Now on | Day 1: Set up the project (2 of 4 tasks finished) |
| Days finished | 0 of 70 |
| Next task | Create the GitHub, Supabase and Clerk accounts, then push the code to a private repository |
| Waiting for | The accounts. Day 2 starts after the push, because of rule 1 |

No application code is written yet.

---

## Work log

<!-- Paste new entries directly below this line. -->

### 12 December 2026: Day 1, Set up the project (in progress)

**Done**

- [x] **Prepared the computer**
  - [x] Installed Node.js 26.15.0 LTS with `fnm`. The old 23.3.0 is still there
  - [x] Checked that Java, Maven, Node.js and Git run
- [x] **Created the repository**
  - [x] Started Git on the branch `main`
  - [x] Added a `.gitignore` that keeps secrets and build files out
  - [x] Created the folders `apps/web` and `services/backend`
  - [x] Wrote the [README](README.md)
  - [x] Made the first commit

**Tests:** exported the files to an empty folder and followed the README there: `passed=171 failed=0`. No password or key was found in the files.

**Problems and fixes:** the Next.js installer refuses a folder that holds a `.gitkeep`, so the two empty folders hold a `.gitignore` instead.

**Not finished**

- [ ] **Create the accounts** (Day 1)
  - [ ] GitHub, with two-step login
  - [ ] Supabase, with two-step login
  - [ ] Clerk, with two-step login
- [ ] **Upload the code** (Day 1)
  - [ ] Check that the name and email on the first commit are the right ones
  - [ ] Create an empty, private GitHub repository called `careerpilot`
  - [ ] Push, then check on GitHub that it says "Private"
- [ ] **Make new terminals use Node.js 26** (before Day 4). They still start 23.3.0

**Rules check**

- [ ] 1. Finished and tested before the next task: Day 1 is still open
- [x] 2. Work committed
- [x] 3. No password, key or real resume in Git
- [x] 4. "Wrong user" tests: no new table, page or endpoint today
- [x] 5. Code and amendment agree: no application code yet

### 12 December 2026: Planning and design (before Day 1)

**Done**

- [x] **Checked the v1.0 blueprint and closed its gaps**
  - [x] Compared the blueprint with the database schema
  - [x] Wrote the [v1.1 amendment](docs/spec/CareerPilot_v1.1_Amendment.md), which explains every change
  - [x] Fixed 14 gaps in the [schema](docs/spec/sql/v1.1_reference_schema.sql) (revision 2), such as account deletion, consent checks and double submission
- [x] **Designed a new feature: recommended jobs from the confirmed profile**
  - [x] Wrote the rules in section 9.1 of the amendment
  - [x] Added them to the schema (revision 3, now 48 tables)
  - [x] Wrote 14 new tests for the feature
- [x] **Wrote the day-by-day plan**
  - [x] Created [plan.md](plan.md): 10 weeks, 70 days, with tasks and subtasks
  - [x] Corrected the order for splitting the schema into six database migrations
- [x] **Checked the computer**
  - [x] Java 26.0.1, Maven 3.9.16, Node.js 23.3.0 and Git 2.49.0 all run

**Tests:** the schema tests end with `passed=171 failed=0`.

**Not finished**

- [x] Node.js 23.3.0 is a short-term version and must be replaced with the LTS version (done on Day 1)
- [ ] The six migrations have not been run with Flyway or on Supabase (Day 3)

### Earlier: First design

**Date:** _add the date_

**Done**

- [x] Wrote the [v1.0 blueprint](docs/spec/CareerPilot_v1.0_Blueprint.pdf)
- [x] Wrote the first version of the database schema and its tests

---

## Empty entry to copy

```markdown
### <date>: Day <number>, <title from plan.md>

**Done**

- [x] **<task>**
  - [x] <subtask>
  - [x] <subtask>

**Tests:** <what you ran, and the result>

**Problems and fixes:** <what went wrong, and how you fixed it, or "None">

**Not finished**

- [ ] <task, and the day you will do it>

**Rules check**

- [ ] 1. Finished and tested before the next task
- [ ] 2. Work committed
- [ ] 3. No password, key or real resume in Git
- [ ] 4. Every new table, page and endpoint has a "wrong user" test
- [ ] 5. Code and amendment agree

**Hours:** <number>
```
