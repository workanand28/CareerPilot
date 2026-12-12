# CareerPilot AI

CareerPilot AI helps people find jobs that fit their confirmed profile, prepare a truthful tailored resume for each one, and track their applications.

**Status:** early. The database schema is ready, and the backend starts but has no features yet. The website is not built yet.

## Folders

| Folder | What it holds |
|---|---|
| `apps/web` | The website (Next.js, TypeScript). Empty until Day 4 of the plan |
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

### Backend

```shell
cd services/backend
mvn spring-boot:run
```

Open http://localhost:8080/actuator/health. It must say `"status":"UP"`. Every other address answers 401 until you send a Clerk token. Press `Ctrl+C` to stop.

You do not need any settings to start it. To use your own Clerk account, copy `.env.example` to `.env` and fill it in.

Run the tests with `mvn verify`.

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
