# CareerPilot AI

[![Checks](https://github.com/workanand28/CareerPilot/actions/workflows/checks.yml/badge.svg)](https://github.com/workanand28/CareerPilot/actions/workflows/checks.yml)

CareerPilot AI helps people find jobs that fit their confirmed profile, prepare a truthful tailored resume for each one, and track their applications.

It is in early development. You can sign up, sign in and see your account, but there are no job features yet.

## What works today

Day 6 of 70 is done (18 December 2026).

| Part | Works now | Next |
|---|---|---|
| Website | Landing page, sign-up with email verification, sign-in, sign-out and a dashboard that shows your email and plan | Profile pages (Day 9) |
| Backend | Accepts sign-ins from the website, creates a workspace for each new user and answers `GET /api/v1/me` and `GET /api/v1/workspaces/current` | Profile endpoints (Day 8) |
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
- Maven 3.9 or newer
- Node.js 26 LTS. The exact version is in `.node-version`
- Git
- A free [Clerk](https://clerk.com) account for the website. It handles sign-up and sign-in
- A free [Supabase](https://supabase.com) account, only if you want to keep the data of the backend
- Microsoft Edge, only for the browser tests. Windows already has it

Docker and a local PostgreSQL are not needed.

## How to run it

The dashboard needs both the website and the backend. Start each one in its own terminal.

### Website

Run these commands in `apps/web`. Do the first two steps once.

1. Install the packages with `npm ci`.
2. Copy `.env.example` to `.env.local` and put in the two keys of your Clerk application. They are in the Clerk dashboard under **Configure > API keys**. Use the development keys.
3. Start the website with `npm run dev` and open http://localhost:3000. Press `Ctrl+C` to stop.

| What you want | Command |
|---|---|
| Check the code | `npm run lint` |
| Check the types | `npm run typecheck` |
| Build it as for the live website | `npm run build` |
| Run the browser tests. Stop the website and the backend first | `npm test` |

The browser tests use Microsoft Edge, `.env.local` and the backend's `.env` with your `CLERK_ISSUER`. They start the website and a backend with a temporary database by themselves, and create two made-up users in your Clerk development application.

To try sign-up without a real email address, use one like `name+clerk_test@example.com`. No email is sent, and the code is always `424242`. This works only with development keys.

### Add a dashboard page

1. Create it in `app/(dashboard)`, and start the page with `await auth.protect()`. `npm run lint` fails without it.
2. Add its address to the menu in `components/dashboard/app-sidebar.tsx`.
3. Add its address to `tests/signed-out.spec.ts`.
4. Get its data from the backend with a function in `lib/backend.ts`.

### Backend

Run these commands in `services/backend`.

| What you want | Command |
|---|---|
| Try it without any account. The data is gone when you stop it | `mvn spring-boot:test-run@local` |
| Run it with your Supabase database. Do the setup below first | `mvn spring-boot:run` |
| Run the tests | `mvn verify` |

Then open http://localhost:8080/actuator/health. It must say `"status":"UP"`. Every other address answers 401 without a Clerk token, so use it through the website. Press `Ctrl+C` to stop.

To accept sign-ins, the backend needs your `CLERK_ISSUER` and `CLERK_SECRET_KEY` in `.env`, also when it runs with the temporary database (step 3 below). It uses the secret key to ask Clerk for the email of each new user. Without it, a new user sees "We could not load this page".

### Add an endpoint

1. Take the user from `@AuthenticationPrincipal CurrentUser user`. Never take a user id or a workspace id from the request.
2. Read and write user data inside `TenantTransaction.run(user, ...)`, not with `@Transactional`. Without it, the database returns no rows.
3. Add a "wrong user" test, as in `AccountTests`.

### Set up a Supabase database

You do this once for each new database.

1. In Supabase, create a project in the region closest to your users. Generate the database password there and save it in a password manager.
2. Check the [Data API settings](https://supabase.com/dashboard/project/_/integrations/data_api/settings): `cp` must not be in the list of exposed schemas.
3. In `services/backend`, copy `.env.example` to `.env`. From the Clerk dashboard, **Configure > API keys**, set `CLERK_ISSUER` to the Frontend API URL and `CLERK_SECRET_KEY` to the secret key, the same one as in `apps/web/.env.local`. With the example values the backend starts, but it cannot check a sign-in.
4. In Supabase, click **Connect** and choose **Session pooler**. Copy the host, the user and your password to the three database lines in `.env`.
5. Run the setup. It creates the roles `cp_owner`, `cp_app` and `cp_system`, gives the last two strong passwords, and saves those in `.env`:

   ```shell
   mvn -q test-compile exec:exec@database-setup
   ```

6. Copy the new passwords from `.env` to your password manager.
7. Start the backend with `mvn spring-boot:run`. Flyway creates the 48 tables.

If the database was already set up by someone else, get `DB_APP_PASSWORD` and `DB_SYSTEM_PASSWORD` from them before step 5. The setup never replaces a password that is in use.

### Change the database

Add a new file such as `V7__what_changes.sql` to `services/backend/src/main/resources/db/migration`, and make the same change in the [schema document](docs/spec/sql/v1.1_reference_schema.sql). A test fails when the two differ. Never edit a migration that has already run.

A new table with user data needs `workspace_id` and its row rules. Then add rows for it to `SEED` in `IsolationTests`: the test fails until you do, and then checks that one user cannot read or change another user's rows. A new table without user data needs a line in `SHARED` in the same test.

### Database schema tests

They start a temporary PostgreSQL 17 by themselves:

```shell
cd docs/spec/sql/schema-check
mvn -q exec:exec
```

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

## Documents

- [plan.md](plan.md): what to build each day
- [task.md](task.md): what is finished
- [v1.1 amendment](docs/spec/CareerPilot_v1.1_Amendment.md): the current design. It wins over the blueprint
- v1.0 blueprint: the original design. It is confidential, so it is not in this repository
- [Database schema](docs/spec/sql/v1.1_reference_schema.sql): it wins for tables and columns

## Rules

- This repository is public. Everything you push can be read by anyone.
- Never commit a password, a key, a real resume or the v1.0 blueprint. Keep secrets in `.env` files, which Git ignores.
