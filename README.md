# CareerPilot AI

CareerPilot AI helps people find jobs that fit their confirmed profile, prepare a truthful tailored resume for each one, and track their applications.

**Status:** early. You can sign up, sign in and see an empty dashboard. The backend starts and creates its database tables. The two are not connected yet, and there are no features.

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

Docker and a local PostgreSQL are not needed.

## How to run it

### Website

Run these commands in `apps/web`. Do the first two steps once.

1. Install the packages with `npm ci`.
2. Copy `.env.example` to `.env.local` and put in the two keys of your Clerk application. They are in the Clerk dashboard under **Configure > API keys**. Use the development keys.
3. Start the website with `npm run dev` and open http://localhost:3000. Press `Ctrl+C` to stop.

| What you want | Command |
|---|---|
| Check the code | `npm run lint` |
| Build it as for the live website | `npm run build` |
| Run the browser tests. They use Microsoft Edge and need `.env.local` | `npm test` |

To try sign-up without a real email address, use one like `name+clerk_test@example.com`. No email is sent, and the code is always `424242`. This works only with development keys.

### Add a dashboard page

1. Create it in `app/(dashboard)`, and start the page with `await auth.protect()`. `npm run lint` fails without it.
2. Add its address to the menu in `components/dashboard/app-sidebar.tsx`.
3. Add its address to `tests/signed-out.spec.ts`.

### Backend

Run these commands in `services/backend`.

| What you want | Command |
|---|---|
| Try it without any account. The data is gone when you stop it | `mvn spring-boot:test-run@local` |
| Run it with your Supabase database. Do the setup below first | `mvn spring-boot:run` |
| Run the tests | `mvn verify` |

Then open http://localhost:8080/actuator/health. It must say `"status":"UP"`. Every other address answers 401 until you send a Clerk token. Press `Ctrl+C` to stop.

### Set up a Supabase database

You do this once for each new database.

1. In Supabase, create a project in the region closest to your users. Generate the database password there and save it in a password manager.
2. Check the [Data API settings](https://supabase.com/dashboard/project/_/integrations/data_api/settings): `cp` must not be in the list of exposed schemas.
3. In `services/backend`, copy `.env.example` to `.env`.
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

### Database schema tests

They start a temporary PostgreSQL 17 by themselves:

```shell
cd docs/spec/sql/schema-check
mvn -q exec:exec
```

The last line must be `passed=171 failed=0`. The first run takes longer, because Maven downloads PostgreSQL.

## Documents

- [plan.md](plan.md): what to build each day
- [task.md](task.md): what is finished
- [v1.1 amendment](docs/spec/CareerPilot_v1.1_Amendment.md): the current design. It wins over the blueprint
- v1.0 blueprint: the original design. It is confidential, so it is not in this repository
- [Database schema](docs/spec/sql/v1.1_reference_schema.sql): it wins for tables and columns

## Rules

- This repository is public. Everything you push can be read by anyone.
- Never commit a password, a key, a real resume or the v1.0 blueprint. Keep secrets in `.env` files, which Git ignores.
