# CareerPilot AI

[![Checks](https://github.com/workanand28/CareerPilot/actions/workflows/checks.yml/badge.svg)](https://github.com/workanand28/CareerPilot/actions/workflows/checks.yml)

CareerPilot AI helps people find jobs that fit their confirmed profile, prepare a truthful tailored resume for each one, and track their applications.

It is in early development. You can sign up, sign in and see your account, but there are no job features yet.

## What works today

Week 1 of 10 is done (18 December 2026). Its code has the Git tag `week-1`.

| Part | Works now | Next |
|---|---|---|
| Website | Landing page, sign-up with email verification, sign-in, sign-out and a dashboard that shows your email and plan | Profile pages (Day 9) |
| Backend | Accepts sign-ins from the website, creates a workspace for each new user and answers `GET /api/v1/me` and `GET /api/v1/workspaces/current`. The candidate's profile: `GET`, `POST` and `PUT /api/v1/candidate/profile`, `PUT /api/v1/candidate/eligibility`, and five sections (`skills`, `projects`, `experiences`, `education` and `certifications`), each with `GET`, `POST`, `PUT` and `DELETE`. Every change saves a new version of the profile | Resume upload and the background worker (Day 10) |
| Database | 48 tables on Supabase. Rules in the database keep each user's data apart, and tests check this for every table | |
| Automatic checks on GitHub | On every push: the backend's build and tests, the schema tests, and the website's lint, type check and build | |

[task.md](task.md) has the details of each day, and [plan.md](plan.md) has all 70 days.

## Folders

| Folder | What it holds |
|---|---|
| `apps/web` | The website (Next.js 16, TypeScript, Tailwind CSS, shadcn/ui) |
| `services/backend` | The API and background workers (Spring Boot 4.2, Java 21) |
| `docs/spec` | The design documents |
| `docs/spec/sql` | The database schema and its tests |

## What you need

- JDK 21 or newer
- Maven 3.9 or newer. Without Maven, use the Maven wrapper in `services/backend`: write `./mvnw` (macOS, Linux, Git Bash) or `.\mvnw.cmd` (PowerShell) where this page says `mvn`. Only the browser tests need a real `mvn`, because they start the backend with it
- Node.js 26 LTS. The exact version is in `.node-version`. `fnm use` reads that file; with nvm, run `nvm install 26`
- Git
- A free [Clerk](https://clerk.com) account. It handles sign-up and sign-in
- A free [Supabase](https://supabase.com) account, only if you want to keep the data of the backend
- Microsoft Edge, only for the browser tests. Windows already has it. On macOS or Linux, install it, or run `npx playwright install msedge` in `apps/web`

Docker and a local PostgreSQL are not needed. The temporary database that the tests use runs on Windows (x64), macOS (Intel and Apple) and Linux (x64), but not as the Linux user `root`.

The website uses port 3000 and the backend port 8080. Both must be free: the backend accepts sign-ins only from http://localhost:3000.

## First run

This gets you from nothing to your own account on the dashboard, without Supabase. The commands start in the top folder of the repository, unless a step names another folder.

1. Get the code:

   ```shell
   git clone https://github.com/workanand28/CareerPilot.git
   cd CareerPilot
   ```

2. In the Clerk dashboard, create an application with **Email** as the way to sign in. Keep the email verification code on, and do not make a username or a phone number required. Its development keys start with `pk_test_` and `sk_test_`.
3. In `apps/web`, copy `.env.example` to `.env.local`, for example with `cp .env.example .env.local` (in cmd: `copy`). Put in the two keys from the Clerk dashboard, **Configure > API keys**.
4. In `services/backend`, copy `.env.example` to `.env`. Set `CLERK_ISSUER` to the **Frontend API URL** from the same Clerk page, such as `https://your-app.clerk.accounts.dev`, with no `/` at the end. Set `CLERK_SECRET_KEY` to the same secret key as in step 3. Leave the database lines as they are.
5. In `apps/web`, install the packages with `npm ci`.
6. In `services/backend`, start the backend with a temporary database: `mvn spring-boot:test-run@local`. The first start downloads a lot and takes a few minutes. It is ready when http://localhost:8080/actuator/health says `"status":"UP"`.
7. In a second terminal, in `apps/web`, start the website with `npm run dev`.
8. Open http://localhost:3000 and sign up. With an address like `name+clerk_test@example.com`, no email is sent and the code is always `424242` (development keys only). The dashboard shows your email and the Free plan.

Press `Ctrl+C` in each terminal to stop. The temporary database, with your account, is gone when the backend stops. To keep the data, [set up a Supabase database](#set-up-a-supabase-database).

## How to run it

The dashboard needs both the website and the backend. Start each one in its own terminal.

### Website

Run these commands in `apps/web`.

| What you want | Command |
|---|---|
| Start it on http://localhost:3000 | `npm run dev` |
| Check the code | `npm run lint` |
| Check the types | `npm run typecheck` |
| Build it as for the live website | `npm run build` |
| Run the browser tests. Stop the website and the backend first | `npm test` |

The browser tests need Microsoft Edge, `apps/web/.env.local`, and `CLERK_ISSUER` and `CLERK_SECRET_KEY` in `services/backend/.env`. They start the website and a backend by themselves, and create two made-up users, Anna and Ben, in your Clerk development application. The backend must start within 5 minutes, so before the first run, run `mvn test-compile` once in `services/backend`.

The backend of the browser tests uses a temporary database. To use the Supabase database in `services/backend/.env` instead, as in the weekly check, set `TEST_DATABASE` to `supabase`. Anna and Ben are then saved in that database.

| Shell | Command |
|---|---|
| bash, zsh, Git Bash | `TEST_DATABASE=supabase npm test` |
| PowerShell | `$env:TEST_DATABASE="supabase"; npm test; Remove-Item Env:TEST_DATABASE` |

### Backend

Run these commands in `services/backend`.

| What you want | Command |
|---|---|
| Try it without Supabase. The data is gone when you stop it | `mvn spring-boot:test-run@local` |
| Run it with your Supabase database. Do the setup below first | `mvn spring-boot:run` |
| Run the tests | `mvn verify` |

After either of the first two commands, open http://localhost:8080/actuator/health. It must say `"status":"UP"`. Every other address answers 401 without a Clerk token, so use it through the website. Press `Ctrl+C` to stop.

Both ways need `CLERK_ISSUER` and `CLERK_SECRET_KEY` in `.env` ([First run](#first-run), step 4). The backend uses the secret key to ask Clerk for the email of each new user. Without the two lines it still starts, but no sign-in works, and the dashboard shows "We could not load this page".

To start it from an IDE, use `services/backend` as the working folder and turn on the Spring profile `dev`. Maven does both by itself.

### Set up a Supabase database

You do this once for each new database.

1. In Supabase, create a project with PostgreSQL 17, in the region closest to your users. The setup stops on any other version. Generate the database password there and save it in a password manager.
2. In the [Data API settings](https://supabase.com/dashboard/project/_/integrations/data_api/settings), never add the schema `cp` to the exposed schemas. Step 4 creates it.
3. In Supabase, click **Connect** and choose **Session pooler**. In `services/backend/.env`, put the host in `DB_URL` in place of `YOUR-POOLER-HOST`, and keep port 5432 and `?sslmode=require`. Set `DB_MIGRATION_USER` to the user shown there, such as `postgres.abcdefghijkl`, and `DB_MIGRATION_PASSWORD` to the password of step 1. Do not paste the whole connection string.
4. In `services/backend`, run the setup. It creates the roles `cp_owner`, `cp_app` and `cp_system`, gives the last two strong passwords, and saves those in `.env`:

   ```shell
   mvn -q test-compile exec:exec@database-setup
   ```

5. Copy the new passwords from `.env` to your password manager.
6. Start the backend with `mvn spring-boot:run`. Flyway creates the 48 tables.

If the database was already set up by someone else, get `DB_APP_PASSWORD` and `DB_SYSTEM_PASSWORD` from them before step 4. The setup never replaces a password that is in use.

### Database schema tests

They start a temporary PostgreSQL 17 by themselves. From the top folder of the repository:

```shell
cd docs/spec/sql/schema-check
mvn -q exec:exec
```

Without Maven, run `../../../../services/backend/mvnw -q exec:exec` there instead (in PowerShell: `..\..\..\..\services\backend\mvnw.cmd -q exec:exec`).

The last line must be `passed=171 failed=0`. The first run takes longer, because Maven downloads PostgreSQL.

The backend's tests use the same temporary PostgreSQL. To change its version, change it in `services/backend/pom.xml` and in `docs/spec/sql/schema-check/pom.xml`. A backend test fails until the two match.

### Checks on GitHub

Every push and pull request runs three checks on GitHub, as set in `.github/workflows/checks.yml`:

| Check | What it runs |
|---|---|
| Backend build and tests | `./mvnw verify` in `services/backend`, with Java 21 |
| Schema tests | The schema tests above, with the backend's Maven wrapper |
| Website lint, type check and build | `npm ci`, `npm run lint`, `npm run typecheck` and `npm run build` in `apps/web` |

The results are on the repository's **Actions** tab, and next to each commit. They need no secrets, so they also run for a pull request from someone else's copy of the repository.

The browser tests do not run on GitHub, because they need the keys of a Clerk application. Run them on your computer with `npm test`.

## Making changes

### Add a dashboard page

In `apps/web`:

1. Create it in `app/(dashboard)`, and start the page with `await auth.protect()`. `npm run lint` fails without it.
2. Add its address to the menu in `components/dashboard/app-sidebar.tsx`.
3. Add its address to `tests/signed-out.spec.ts`.
4. Get its data from the backend with a function in `lib/backend.ts`.

### Add an endpoint

In `services/backend`:

1. Take the user from `@AuthenticationPrincipal CurrentUser user`. Never take a user id or a workspace id from the request.
2. Read and write user data inside `tenant.run(user, () -> ...)`, where `tenant` is the `TenantTransaction` bean, not with `@Transactional`. Without it, the database returns no rows.
3. Check the request with annotations such as `@NotBlank` and `@Valid @RequestBody`. For a rule that needs two fields, throw `ApiException.invalidField`. Either way, the client gets `INVALID_REQUEST` and the field.
4. To change the candidate's profile or one of its sections, do it in `history.change(user, profile -> ...)`, where `history` is the `ProfileHistory` bean, inside `tenant.run`. It saves the change as a new version of the profile, which A 9.2 requires. A new section needs only a `Section` in `Sections` and a class in `SectionController`.
5. Add a "wrong user" test, as in `AccountTests`, `ProfileTests` and `ProfileIsolationTests`.

### Change the database

Add a new file such as `V7__what_changes.sql` to `services/backend/src/main/resources/db/migration`, and make the same change in the [schema document](docs/spec/sql/v1.1_reference_schema.sql). A test fails when the two differ. Never edit a migration that has already run.

A new table with user data needs `workspace_id` and row-level security policies, as in `V6`. Then add rows for it to `SEED` in `IsolationTests`: the test fails until you do, and then checks that one user cannot read or change another user's rows. A new table without user data needs a line in `SHARED` in the same test. A new table also changes the count of 48 tables in `DatabaseTests`.

## Documents

- [plan.md](plan.md): what to build each day
- [task.md](task.md): what is finished
- [v1.1 amendment](docs/spec/CareerPilot_v1.1_Amendment.md): the current design. It wins over the blueprint
- v1.0 blueprint: the original design. It is confidential, so it is not in this repository
- [Database schema](docs/spec/sql/v1.1_reference_schema.sql): it wins for tables and columns

## Rules

- This repository is public. Everything you push can be read by anyone.
- Never commit a password, a key, a real resume or the v1.0 blueprint. Keep secrets in `.env` files, which Git ignores.
