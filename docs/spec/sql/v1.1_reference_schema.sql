-- =============================================================================
-- CareerPilot AI: v1.1 reference schema, revision 3 (12 December 2026)
-- Companion to docs/spec/CareerPilot_v1.1_Amendment.md (supersedes v1.0 §6.6-§6.8).
-- Revision 2 closes the gaps found when revision 1 was checked against v1.0.
-- Revision 3 adds job recommendations from the confirmed profile.
-- The amendment, section 12, lists every change.
--
-- This is ONE reviewable file. The real build splits PART 1 into Flyway
-- migrations with the same statements in the same order, by section number:
-- V1 identity and plans (1-3), V2 sources and jobs (4-5), V3 workspace and
-- candidate (6-7), V4 resumes and matching (8-9), V5 applications (10),
-- V6 operations, rules, row security, grants and seed (11-16). Row security
-- arrives in V6, so never deploy only some of them.
--
-- Checked against PostgreSQL 17 (embedded) by the isolation/quota/state-machine
-- test harness described in the amendment, Appendix C.
--
-- How it is applied
--   PART 0 runs once per database, out of band, as a role with CREATEROLE
--          (on Supabase: the `postgres` role over a direct connection).
--          Login passwords for cp_app / cp_system are set afterwards from the
--          secret manager: ALTER ROLE cp_app PASSWORD '...';
--   PART 1 runs as cp_owner. Flyway connects as `postgres` and runs
--          `SET ROLE cp_owner` before each migration (beforeEachMigrate.sql),
--          so every object is owned by cp_owner.
--
-- Roles
--   cp_owner  NOLOGIN. Owns every object. Never used by a running service.
--   cp_app    API process and tenant workers. Not owner, no BYPASSRLS.
--   cp_system Discovery worker. Shared catalogue only; no candidate data.
--
-- Tenant context (set by the application at the start of EVERY transaction):
--   SELECT set_config('app.workspace_id', :workspaceId, true),
--          set_config('app.user_id',      :userId,      true);
--   `true` = transaction-local, so a pooled connection cannot carry one
--   tenant's context into the next request. No context = no rows.
-- =============================================================================


-- =============================================================================
-- PART 0: roles and schema (once per database)
-- =============================================================================
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'cp_owner') THEN
    CREATE ROLE cp_owner NOLOGIN;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'cp_app') THEN
    CREATE ROLE cp_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'cp_system') THEN
    CREATE ROLE cp_system LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
END $$;

-- Lets the migration user `SET ROLE cp_owner` (needed on PG16+ for non-superusers).
GRANT cp_owner TO CURRENT_USER;

-- Schema `cp` is not in Supabase's exposed Data API schemas, so anon /
-- authenticated / service_role have no path to it.
CREATE SCHEMA IF NOT EXISTS cp AUTHORIZATION cp_owner;


-- =============================================================================
-- PART 1: objects (run as cp_owner)
-- =============================================================================
SET ROLE cp_owner;

REVOKE ALL ON SCHEMA cp FROM PUBLIC;
GRANT USAGE ON SCHEMA cp TO cp_app, cp_system;

-- Functions are not executable by PUBLIC; each one is granted explicitly.
-- (Must be the global form: per-schema defaults cannot revoke a global grant.)
ALTER DEFAULT PRIVILEGES REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;


-- -----------------------------------------------------------------------------
-- 1. Context helpers
-- -----------------------------------------------------------------------------
CREATE FUNCTION cp.current_workspace_id() RETURNS uuid
  LANGUAGE sql STABLE PARALLEL SAFE
  AS $$ SELECT NULLIF(current_setting('app.workspace_id', true), '')::uuid $$;

CREATE FUNCTION cp.current_user_id() RETURNS uuid
  LANGUAGE sql STABLE PARALLEL SAFE
  AS $$ SELECT NULLIF(current_setting('app.user_id', true), '')::uuid $$;

GRANT EXECUTE ON FUNCTION cp.current_workspace_id(), cp.current_user_id() TO cp_app, cp_system;


-- -----------------------------------------------------------------------------
-- 2. Plans and entitlements (v1.0 used both plan_id and plan_code: it is plan_code)
-- -----------------------------------------------------------------------------
CREATE TABLE cp.plans (
  code       text PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]*$'),
  name       text NOT NULL,
  is_active  boolean NOT NULL DEFAULT true
);

CREATE TABLE cp.plan_entitlements (
  plan_code   text NOT NULL REFERENCES cp.plans (code),
  entitlement text NOT NULL CHECK (entitlement IN (
                'SEARCH_PROFILES_MAX', 'KITS_PER_DAY', 'VARIANTS_PER_DAY',
                'IMPORTS_PER_DAY', 'API_SUBMISSIONS_PER_DAY',
                -- feature levels (v1.0 §15.2): 1 = basic, 2 = advanced
                'ATS_ANALYSIS_LEVEL', 'MATCHING_LEVEL', 'ANALYTICS_LEVEL',
                -- copied into task_queue.priority when a tenant task is enqueued
                'TASK_PRIORITY')),
  value       integer NOT NULL CHECK (value >= 0),
  PRIMARY KEY (plan_code, entitlement)
);


-- -----------------------------------------------------------------------------
-- 3. Identity (reached through owner-run functions; RLS enabled, not forced)
-- -----------------------------------------------------------------------------
CREATE TABLE cp.users (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  clerk_user_id  text NOT NULL UNIQUE,
  email          text NOT NULL,
  status         text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DELETED')),
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  deleted_at     timestamptz
);

CREATE TABLE cp.workspaces (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name        text NOT NULL,
  plan_code   text NOT NULL DEFAULT 'FREE' REFERENCES cp.plans (code),
  timezone    text NOT NULL DEFAULT 'Asia/Kolkata',   -- validated in the API (java.time.ZoneId)
  status      text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETING')),
  created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.workspace_members (
  workspace_id  uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  user_id       uuid NOT NULL REFERENCES cp.users (id) ON DELETE CASCADE,
  member_role   text NOT NULL DEFAULT 'OWNER' CHECK (member_role IN ('OWNER', 'MEMBER')),
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (workspace_id, user_id)
);
CREATE INDEX workspace_members_user_idx ON cp.workspace_members (user_id);

CREATE TABLE cp.platform_admins (
  user_id     uuid PRIMARY KEY REFERENCES cp.users (id) ON DELETE CASCADE,
  granted_at  timestamptz NOT NULL DEFAULT now(),
  granted_by  text NOT NULL
);

CREATE FUNCTION cp.is_platform_admin() RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT 1 FROM cp.platform_admins WHERE user_id = cp.current_user_id()) $$;

-- First authenticated request (or Clerk user.created webhook) provisions the
-- user, a personal workspace and the OWNER membership. Safe under concurrency:
-- INSERT ... ON CONFLICT DO UPDATE locks the users row, so a second request for
-- the same Clerk user waits, then sees the committed workspace. A DELETED user
-- keeps the erased email: a late request must not write it back.
CREATE FUNCTION cp.bootstrap_identity(p_clerk_user_id text, p_email text)
RETURNS TABLE (user_id uuid, workspace_id uuid, member_role text, user_status text, workspace_created boolean)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
#variable_conflict use_column
DECLARE
  v_user uuid; v_status text; v_ws uuid; v_role text; v_created boolean := false;
BEGIN
  IF coalesce(p_clerk_user_id, '') = '' OR coalesce(p_email, '') = '' THEN
    RAISE EXCEPTION 'clerk user id and email are required' USING ERRCODE = '22023';
  END IF;

  INSERT INTO cp.users AS u (clerk_user_id, email)
  VALUES (p_clerk_user_id, p_email)
  ON CONFLICT (clerk_user_id) DO UPDATE
    SET email = CASE WHEN u.status = 'ACTIVE' THEN EXCLUDED.email ELSE u.email END, updated_at = now()
  RETURNING u.id, u.status INTO v_user, v_status;

  IF v_status <> 'ACTIVE' THEN
    RETURN QUERY SELECT v_user, NULL::uuid, NULL::text, v_status, false;
    RETURN;
  END IF;

  SELECT m.workspace_id, m.member_role INTO v_ws, v_role
    FROM cp.workspace_members m
   WHERE m.user_id = v_user
   ORDER BY (m.member_role = 'OWNER') DESC, m.created_at
   LIMIT 1;

  IF v_ws IS NULL THEN
    INSERT INTO cp.workspaces (name) VALUES ('Personal workspace') RETURNING id INTO v_ws;
    INSERT INTO cp.workspace_members (workspace_id, user_id, member_role) VALUES (v_ws, v_user, 'OWNER');
    v_role := 'OWNER';
    v_created := true;
  END IF;

  RETURN QUERY SELECT v_user, v_ws, v_role, v_status, v_created;
END $$;

-- Read-only lookup used on every request (cache it). Never creates anything.
CREATE FUNCTION cp.lookup_identity(p_clerk_user_id text)
RETURNS TABLE (user_id uuid, workspace_id uuid, member_role text, user_status text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
  SELECT u.id, m.workspace_id, m.member_role, u.status
    FROM cp.users u
    LEFT JOIN cp.workspace_members m ON m.user_id = u.id
   WHERE u.clerk_user_id = p_clerk_user_id
   ORDER BY (m.member_role = 'OWNER') DESC, m.created_at
$$;

-- Clerk user.deleted webhook. Idempotent; returns the workspaces the user owned
-- so the caller can enqueue tenant.delete_workspace in the same transaction.
CREATE FUNCTION cp.mark_user_deleted(p_clerk_user_id text) RETURNS SETOF uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_user uuid;
BEGIN
  UPDATE cp.users SET status = 'DELETED', deleted_at = now(), updated_at = now()
   WHERE clerk_user_id = p_clerk_user_id AND status <> 'DELETED'
  RETURNING id INTO v_user;
  IF v_user IS NULL THEN
    RETURN;
  END IF;
  RETURN QUERY
    UPDATE cp.workspaces w SET status = 'DELETING'
      FROM cp.workspace_members m
     WHERE m.workspace_id = w.id AND m.user_id = v_user AND m.member_role = 'OWNER'
    RETURNING w.id;
END $$;

-- Last step of the tenant.delete_workspace task, after the worker has deleted the
-- stored files (v1.0 §14.1 Deletion). Removes the workspace and, by cascade, every
-- tenant row, then erases the email of members who deleted their account. The
-- users row stays as a tombstone so a late request cannot re-provision the user.
-- Returns false when the workspace is already gone, so a retry is harmless.
-- The cascade also removes the task_queue row of the task that is running:
-- complete_task then returns false, which the worker treats as success.
CREATE FUNCTION cp.purge_workspace(p_workspace_id uuid) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_status text; v_members uuid[];
BEGIN
  IF p_workspace_id IS NULL OR p_workspace_id IS DISTINCT FROM cp.current_workspace_id() THEN
    RAISE EXCEPTION 'workspace context does not match the workspace to purge' USING ERRCODE = '42501';
  END IF;
  SELECT status INTO v_status FROM cp.workspaces WHERE id = p_workspace_id FOR UPDATE;
  IF v_status IS NULL THEN
    RETURN false;
  END IF;
  IF v_status <> 'DELETING' THEN
    RAISE EXCEPTION 'workspace is %, not DELETING', v_status USING ERRCODE = '55000';
  END IF;

  SELECT array_agg(user_id) INTO v_members FROM cp.workspace_members WHERE workspace_id = p_workspace_id;
  DELETE FROM cp.workspaces WHERE id = p_workspace_id;
  UPDATE cp.users u SET email = 'erased@invalid', updated_at = now()
   WHERE u.id = ANY (v_members) AND u.status = 'DELETED'
     AND NOT EXISTS (SELECT 1 FROM cp.workspace_members m WHERE m.user_id = u.id);
  RETURN true;
END $$;

-- Schedulers (daily digest, matching sweeps) need the workspace list without
-- reading tenant data.
CREATE FUNCTION cp.list_active_workspaces() RETURNS TABLE (workspace_id uuid, timezone text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$ SELECT id, timezone FROM cp.workspaces WHERE status = 'ACTIVE' ORDER BY id $$;


-- -----------------------------------------------------------------------------
-- 4. Shared registry: sources, companies, boards, employer integrations
-- -----------------------------------------------------------------------------
-- v1.0 mixed discovery and submission in one permission_status. v1.1 splits them.
CREATE TABLE cp.job_sources (
  id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  code                  text NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]*$'),
  name                  text NOT NULL,
  discovery_permission  text NOT NULL CHECK (discovery_permission IN (
                          'PUBLIC_DISCOVERY', 'LICENSED_FEED', 'USER_PROVIDED',
                          'RESTRICTED', 'REVIEW_REQUIRED')),
  submission_mode       text NOT NULL CHECK (submission_mode IN (
                          'LINK_ONLY', 'AUTHORIZED_API_PER_EMPLOYER', 'NOT_PERMITTED')),
  terms_url             text,
  terms_reviewed_at     timestamptz,          -- production discovery requires a review date
  terms_review_notes    text,
  is_active             boolean NOT NULL DEFAULT false,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.companies (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name             text NOT NULL,
  normalized_name  text NOT NULL UNIQUE,
  website          text,
  industry         text,
  created_at       timestamptz NOT NULL DEFAULT now()
);

-- Greenhouse/Lever/Ashby/SmartRecruiters have no global search: discovery needs
-- a curated list of company boards. Users' imports suggest new boards.
CREATE TABLE cp.company_boards (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  source_id            uuid NOT NULL REFERENCES cp.job_sources (id),
  api_region           text NOT NULL DEFAULT 'GLOBAL' CHECK (api_region IN ('GLOBAL', 'EU')),  -- Lever has a separate EU host
  board_token          text NOT NULL,
  company_id           uuid REFERENCES cp.companies (id),
  display_name         text,
  status               text NOT NULL DEFAULT 'SUGGESTED'
                         CHECK (status IN ('SUGGESTED', 'ACTIVE', 'PAUSED', 'REJECTED')),
  suggestion_count     integer NOT NULL DEFAULT 0,
  notes                text,
  last_fetched_at      timestamptz,
  last_job_count       integer,
  last_eligible_count  integer,
  last_error           text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  UNIQUE (source_id, api_region, board_token)
);

-- Replaces v1.0 integration_credentials (keyed by workspace). An employer's
-- Job Board / Postings API key belongs to the employer's board, not to a candidate.
CREATE TABLE cp.employer_integrations (
  id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  board_id                  uuid NOT NULL REFERENCES cp.company_boards (id),
  status                    text NOT NULL DEFAULT 'PENDING'
                              CHECK (status IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'REVOKED')),
  secret_reference          text NOT NULL,  -- secret-manager name; never the key itself
  agreement_reference       text NOT NULL,  -- signed agreement / written authorization
  test_procedure_reference  text,           -- employer-supplied test procedure
  scopes                    text[] NOT NULL DEFAULT '{SUBMIT_APPLICATION}',
  rate_limit_per_minute     integer CHECK (rate_limit_per_minute > 0),
  activated_at              timestamptz,
  expires_at                timestamptz,    -- end of the employer's authorization; NULL = no end date
  suspended_at              timestamptz,
  suspended_reason          text,
  revoked_at                timestamptz,
  created_at                timestamptz NOT NULL DEFAULT now(),
  updated_at                timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT active_needs_test_procedure
    CHECK (status <> 'ACTIVE' OR (activated_at IS NOT NULL AND test_procedure_reference IS NOT NULL))
);
CREATE UNIQUE INDEX employer_integrations_one_active
  ON cp.employer_integrations (board_id) WHERE status = 'ACTIVE';

-- The submission worker calls this when the employer's API rejects the key (v1.0
-- §9.5: pause the connector, alert, do not loop). It can only switch an
-- integration off; switching it on again needs a platform admin.
CREATE FUNCTION cp.suspend_integration(p_integration_id uuid, p_reason text) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
  UPDATE cp.employer_integrations
     SET status = 'SUSPENDED', suspended_at = now(), suspended_reason = left(p_reason, 500), updated_at = now()
   WHERE id = p_integration_id AND status = 'ACTIVE';
  RETURN FOUND;
END $$;

CREATE FUNCTION cp.suggest_company_board(p_source_code text, p_board_token text, p_api_region text DEFAULT 'GLOBAL')
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_source uuid; v_id uuid;
BEGIN
  SELECT id INTO v_source FROM cp.job_sources
   WHERE code = p_source_code AND discovery_permission = 'PUBLIC_DISCOVERY';
  IF v_source IS NULL THEN
    RAISE EXCEPTION 'source % does not support board discovery', p_source_code USING ERRCODE = '22023';
  END IF;
  IF p_board_token IS NULL OR p_board_token !~ '^[A-Za-z0-9._-]{1,100}$' THEN
    RAISE EXCEPTION 'invalid board token' USING ERRCODE = '22023';
  END IF;
  INSERT INTO cp.company_boards AS b (source_id, api_region, board_token, suggestion_count)
  VALUES (v_source, p_api_region, p_board_token, 1)
  ON CONFLICT (source_id, api_region, board_token)
    DO UPDATE SET suggestion_count = b.suggestion_count + 1, updated_at = now()
  RETURNING b.id INTO v_id;
  RETURN v_id;
END $$;


-- -----------------------------------------------------------------------------
-- 5. Jobs (shared catalogue + private imports in one table)
-- -----------------------------------------------------------------------------
CREATE TABLE cp.jobs (
  id                     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  source_id              uuid NOT NULL REFERENCES cp.job_sources (id),
  board_id               uuid REFERENCES cp.company_boards (id),
  owner_workspace_id     uuid REFERENCES cp.workspaces (id) ON DELETE CASCADE,  -- NULL = shared catalogue
  external_job_id        text NOT NULL,
  company_id             uuid REFERENCES cp.companies (id),
  company_name           text NOT NULL,
  title                  text NOT NULL,
  description            text,
  requirements           jsonb NOT NULL DEFAULT '{}',   -- required/preferred skills, degree, etc. (shape: amendment §5.3)
  location_data          jsonb NOT NULL DEFAULT '{}',   -- structured remote eligibility (v1.0 §2.3; shape: amendment §5.3)
  role_category          text,
  employment_type        text,
  experience_min_months  integer CHECK (experience_min_months >= 0),
  experience_max_months  integer,
  salary_min             numeric(14, 2) CHECK (salary_min >= 0),   -- NULL when the listing gives no salary
  salary_max             numeric(14, 2),
  salary_currency        char(3),
  salary_period          text CHECK (salary_period IN ('HOUR', 'MONTH', 'YEAR')),
  application_url        text NOT NULL,
  origin_url             text,      -- where the user saw it (e.g. LinkedIn). Never fetched.
  published_at           timestamptz,
  expires_at             timestamptz,
  source_updated_at      timestamptz,
  is_active              boolean NOT NULL DEFAULT true,
  content_hash           char(64),
  duplicate_of_job_id    uuid REFERENCES cp.jobs (id) ON DELETE SET NULL,  -- same vacancy already listed elsewhere
  fraud_signals          jsonb NOT NULL DEFAULT '[]',
  search_vector          tsvector GENERATED ALWAYS AS
                           (to_tsvector('english', coalesce(title, '') || ' ' || coalesce(description, ''))) STORED,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CHECK (experience_max_months IS NULL OR experience_min_months IS NULL
         OR experience_max_months >= experience_min_months),
  CHECK (salary_max IS NULL OR salary_min IS NULL OR salary_max >= salary_min),
  CONSTRAINT salary_needs_currency_and_period
    CHECK ((salary_min IS NULL AND salary_max IS NULL)
           OR (salary_currency IS NOT NULL AND salary_period IS NOT NULL)),
  CONSTRAINT not_a_duplicate_of_itself CHECK (duplicate_of_job_id <> id)
);
CREATE UNIQUE INDEX jobs_shared_identity  ON cp.jobs (source_id, external_job_id) WHERE owner_workspace_id IS NULL;
CREATE UNIQUE INDEX jobs_private_identity ON cp.jobs (owner_workspace_id, source_id, external_job_id) WHERE owner_workspace_id IS NOT NULL;
CREATE INDEX jobs_active_published ON cp.jobs (is_active, published_at DESC);
CREATE INDEX jobs_search ON cp.jobs USING gin (search_vector);
CREATE INDEX jobs_role_category ON cp.jobs (role_category) WHERE is_active;
CREATE INDEX jobs_content_hash ON cp.jobs (content_hash);
-- Location and skill filters (v1.0 §6.8), used with the @> operator.
CREATE INDEX jobs_location     ON cp.jobs USING gin (location_data jsonb_path_ops);
CREATE INDEX jobs_requirements ON cp.jobs USING gin (requirements jsonb_path_ops);

CREATE TABLE cp.job_ingestion_runs (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  source_id          uuid NOT NULL REFERENCES cp.job_sources (id),
  board_id           uuid REFERENCES cp.company_boards (id),
  status             text NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
  fetched_count      integer NOT NULL DEFAULT 0,
  inserted_count     integer NOT NULL DEFAULT 0,
  updated_count      integer NOT NULL DEFAULT 0,
  deactivated_count  integer NOT NULL DEFAULT 0,
  duplicate_count    integer NOT NULL DEFAULT 0,   -- report line "duplicate listings removed" (v1.0 §10.1)
  error              text,
  started_at         timestamptz NOT NULL DEFAULT now(),
  finished_at        timestamptz
);


-- -----------------------------------------------------------------------------
-- 6. Workspace-level tenant tables
-- -----------------------------------------------------------------------------
CREATE TABLE cp.subscriptions (
  id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id              uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  plan_code                 text NOT NULL REFERENCES cp.plans (code),
  provider                  text NOT NULL,
  provider_subscription_id  text NOT NULL UNIQUE,
  status                    text NOT NULL CHECK (status IN ('TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELLED', 'EXPIRED')),
  current_period_end        timestamptz,
  last_event_at             timestamptz NOT NULL,  -- provider time of the newest event applied
  created_at                timestamptz NOT NULL DEFAULT now(),
  updated_at                timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.consents (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id    uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  user_id         uuid NOT NULL REFERENCES cp.users (id),
  consent_type    text NOT NULL CHECK (consent_type IN (
                    'PRIVACY_NOTICE', 'AI_PROCESSING', 'EMAIL_DIGEST',
                    'API_SUBMISSION', 'OUTCOME_CHECKINS')),
  notice_version  text NOT NULL,
  granted         boolean NOT NULL,
  recorded_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX consents_latest ON cp.consents (workspace_id, consent_type, recorded_at DESC);

CREATE TABLE cp.automation_policies (
  workspace_id                uuid PRIMARY KEY REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  auto_prepare_kits           boolean NOT NULL DEFAULT false,
  daily_kit_limit             integer NOT NULL DEFAULT 10 CHECK (daily_kit_limit BETWEEN 0 AND 50),
  api_submission_enabled      boolean NOT NULL DEFAULT false,
  daily_api_submission_limit  integer NOT NULL DEFAULT 10 CHECK (daily_api_submission_limit BETWEEN 0 AND 50),
  min_match_score_for_auto    smallint NOT NULL DEFAULT 80 CHECK (min_match_score_for_auto BETWEEN 0 AND 100),
  allowed_experience_levels   text[] NOT NULL DEFAULT '{FRESHER,ENTRY_LEVEL}'
                                CHECK (allowed_experience_levels <@ ARRAY['FRESHER', 'ENTRY_LEVEL']),
  max_salary_mismatch_percent smallint NOT NULL DEFAULT 10 CHECK (max_salary_mismatch_percent BETWEEN 0 AND 100),
  paused                      boolean NOT NULL DEFAULT false,
  paused_reason               text,
  updated_at                  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.usage_counters (
  workspace_id               uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  usage_date                 date NOT NULL,            -- workspace-local calendar day
  api_submissions_reserved   integer NOT NULL DEFAULT 0 CHECK (api_submissions_reserved >= 0),
  api_submissions_confirmed  integer NOT NULL DEFAULT 0 CHECK (api_submissions_confirmed >= 0),
  kits_prepared              integer NOT NULL DEFAULT 0 CHECK (kits_prepared >= 0),
  variants_generated         integer NOT NULL DEFAULT 0 CHECK (variants_generated >= 0),
  imports_created            integer NOT NULL DEFAULT 0 CHECK (imports_created >= 0),
  self_submissions_reported  integer NOT NULL DEFAULT 0 CHECK (self_submissions_reported >= 0),
  updated_at                 timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (workspace_id, usage_date),
  CONSTRAINT platform_ceiling CHECK (api_submissions_reserved + api_submissions_confirmed <= 50)
);

CREATE TABLE cp.idempotency_keys (
  workspace_id     uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  idempotency_key  text NOT NULL CHECK (length(idempotency_key) BETWEEN 8 AND 200),
  request_method   text NOT NULL,
  request_path     text NOT NULL,
  request_hash     char(64) NOT NULL,
  status           text NOT NULL DEFAULT 'IN_PROGRESS' CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
  response_status  integer,
  response_body    jsonb,
  created_at       timestamptz NOT NULL DEFAULT now(),
  expires_at       timestamptz NOT NULL DEFAULT now() + interval '24 hours',
  PRIMARY KEY (workspace_id, idempotency_key)
);

CREATE TABLE cp.daily_reports (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id         uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  report_date          date NOT NULL,
  report_type          text NOT NULL DEFAULT 'DAILY_DIGEST',
  metrics              jsonb NOT NULL,
  generation_status    text NOT NULL DEFAULT 'GENERATED' CHECK (generation_status IN ('GENERATED', 'FAILED')),
  delivery_status      text NOT NULL DEFAULT 'PENDING' CHECK (delivery_status IN ('PENDING', 'SENT', 'FAILED', 'SUPPRESSED')),
  provider_message_id  text,
  sent_at              timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  UNIQUE (workspace_id, report_date, report_type)
);

CREATE TABLE cp.notification_logs (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id         uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  event_type           text NOT NULL CHECK (event_type IN (
                         'DAILY_REPORT', 'NEW_HIGH_MATCH_JOB', 'APPLY_KIT_READY',
                         'APPLICATION_SUBMITTED', 'APPLICATION_FAILED', 'ACTION_REQUIRED',
                         'OUTCOME_CHECKIN', 'INTERVIEW_RECEIVED',
                         'SUBSCRIPTION_LIMIT_WARNING', 'AUTOMATION_PAUSED')),
  dedupe_key           text NOT NULL,
  status               text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'SUPPRESSED')),
  provider_message_id  text,
  error                text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  UNIQUE (workspace_id, dedupe_key)
);

CREATE TABLE cp.audit_logs (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id   uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  actor_user_id  uuid REFERENCES cp.users (id),
  action         text NOT NULL,
  target_type    text NOT NULL,
  target_id      text,
  detail         jsonb NOT NULL DEFAULT '{}',
  created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.admin_audit_logs (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  admin_user_id  uuid NOT NULL REFERENCES cp.users (id),
  action         text NOT NULL,
  target_type    text NOT NULL,
  target_id      text,
  detail         jsonb NOT NULL DEFAULT '{}',
  created_at     timestamptz NOT NULL DEFAULT now()
);

-- workspace_id NULL = shared work (job parsing by the discovery worker).
CREATE TABLE cp.ai_task_runs (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id       uuid REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  task_type          text NOT NULL,
  subject_type       text,                  -- what the run was for, e.g. 'resume_variants'
  subject_id         uuid,                  -- (replaces v1.0 resume_generation_logs.variant_id)
  model_id           text NOT NULL,         -- model that answered (may be a fallback)
  prompt_version     text NOT NULL,
  effort             text,
  status             text NOT NULL CHECK (status IN ('SUCCEEDED', 'FAILED', 'REFUSED', 'INVALID_OUTPUT')),
  stop_reason        text,
  input_tokens       integer,
  output_tokens      integer,
  cache_read_tokens  integer,
  cost_usd_estimate  numeric(12, 6),
  created_at         timestamptz NOT NULL DEFAULT now()
);


-- -----------------------------------------------------------------------------
-- 7. Candidate data: ONE profile (one person's facts) per workspace
-- -----------------------------------------------------------------------------
CREATE TABLE cp.candidate_profiles (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id        uuid NOT NULL UNIQUE REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  full_name           text NOT NULL,
  contact_email       text,                 -- for applications; the API falls back to users.email
  phone               text,
  headline            text,
  summary             text,
  experience_months   integer NOT NULL DEFAULT 0 CHECK (experience_months >= 0),  -- employment only
  country_code        char(2),
  city                text,
  work_authorization  jsonb NOT NULL DEFAULT '{}',   -- also sponsorship, relocation, time zone (amendment §5.3)
  profile_version     integer NOT NULL DEFAULT 1,
  confirmed_at        timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id)
);

-- Version history (v1.0 §3.2): the API writes one snapshot of the profile and its
-- child records each time profile_version increases. Append-only.
CREATE TABLE cp.candidate_profile_versions (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id     uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id       uuid NOT NULL,
  profile_version  integer NOT NULL CHECK (profile_version > 0),
  snapshot         jsonb NOT NULL,
  created_by       uuid REFERENCES cp.users (id),
  created_at       timestamptz NOT NULL DEFAULT now(),
  UNIQUE (profile_id, profile_version),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

-- Every child carries workspace_id, and a composite FK makes it impossible to
-- attach a row to another workspace's profile.
CREATE TABLE cp.candidate_skills (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id         uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id           uuid NOT NULL,
  skill_name           text NOT NULL,
  proficiency          text,
  years_of_experience  numeric(4, 1),
  evidence             text,
  origin               text NOT NULL DEFAULT 'USER' CHECK (origin IN ('RESUME', 'USER')),
  fact_status          text NOT NULL DEFAULT 'EXTRACTED' CHECK (fact_status IN ('EXTRACTED', 'CONFIRMED')),
  UNIQUE (profile_id, skill_name),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.candidate_experiences (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id      uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id        uuid NOT NULL,
  employer          text NOT NULL,
  title             text NOT NULL,
  employment_type   text NOT NULL CHECK (employment_type IN ('FULL_TIME', 'PART_TIME', 'INTERNSHIP', 'CONTRACT', 'FREELANCE')),
  start_date        date,
  end_date          date,
  responsibilities  text,
  origin            text NOT NULL DEFAULT 'USER' CHECK (origin IN ('RESUME', 'USER')),
  fact_status       text NOT NULL DEFAULT 'EXTRACTED' CHECK (fact_status IN ('EXTRACTED', 'CONFIRMED')),
  CHECK (end_date IS NULL OR start_date IS NULL OR end_date >= start_date),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.candidate_projects (
  id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id          uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id            uuid NOT NULL,
  project_name          text NOT NULL,
  description           text,
  personal_contribution text,
  technologies          text[] NOT NULL DEFAULT '{}',
  project_url           text,
  start_date            date,
  end_date              date,
  origin                text NOT NULL DEFAULT 'USER' CHECK (origin IN ('RESUME', 'USER')),
  fact_status           text NOT NULL DEFAULT 'EXTRACTED' CHECK (fact_status IN ('EXTRACTED', 'CONFIRMED')),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.candidate_education (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id     uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id       uuid NOT NULL,
  institution      text NOT NULL,
  degree           text,
  discipline       text,
  start_date       date,
  end_date         date,
  graduation_year  smallint,
  origin           text NOT NULL DEFAULT 'USER' CHECK (origin IN ('RESUME', 'USER')),
  fact_status      text NOT NULL DEFAULT 'EXTRACTED' CHECK (fact_status IN ('EXTRACTED', 'CONFIRMED')),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.candidate_certifications (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id  uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id    uuid NOT NULL,
  name          text NOT NULL,
  issuer        text,
  issued_on     date,
  origin        text NOT NULL DEFAULT 'USER' CHECK (origin IN ('RESUME', 'USER')),
  fact_status   text NOT NULL DEFAULT 'EXTRACTED' CHECK (fact_status IN ('EXTRACTED', 'CONFIRMED')),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.approved_answers (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id   uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id     uuid NOT NULL,
  question_type  text NOT NULL,
  answer_text    text NOT NULL,
  approved_by    uuid NOT NULL REFERENCES cp.users (id),
  approved_at    timestamptz NOT NULL DEFAULT now(),
  UNIQUE (profile_id, question_type),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);


-- -----------------------------------------------------------------------------
-- 8. Resumes (originals immutable; variants are structured JSON rendered to files)
-- -----------------------------------------------------------------------------
CREATE TABLE cp.resume_documents (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id       uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  original_filename  text NOT NULL,
  storage_key        text NOT NULL UNIQUE,
  mime_type          text NOT NULL CHECK (mime_type IN (
                       'application/pdf',
                       'application/vnd.openxmlformats-officedocument.wordprocessingml.document')),
  size_bytes         integer NOT NULL CHECK (size_bytes > 0),
  file_sha256        char(64) NOT NULL,
  scan_status        text NOT NULL DEFAULT 'PENDING' CHECK (scan_status IN ('PENDING', 'CLEAN', 'INFECTED', 'FAILED')),
  parser_status      text NOT NULL DEFAULT 'PENDING' CHECK (parser_status IN ('PENDING', 'PARSING', 'PARSED', 'FAILED')),
  is_primary         boolean NOT NULL DEFAULT false,
  created_at         timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  UNIQUE (workspace_id, file_sha256),
  CONSTRAINT only_clean_files_are_parsed     -- v1.0 §13.2: a failed malware scan prevents parsing
    CHECK (parser_status IN ('PENDING', 'FAILED') OR scan_status = 'CLEAN')
);
CREATE UNIQUE INDEX resume_documents_one_primary ON cp.resume_documents (workspace_id) WHERE is_primary;

CREATE TABLE cp.resume_parses (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id    uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  resume_id       uuid NOT NULL,
  parser_version  text NOT NULL,
  model_id        text,
  status          text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
  parsed_json     jsonb,
  error           text,
  created_at      timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (resume_id, workspace_id) REFERENCES cp.resume_documents (id, workspace_id) ON DELETE CASCADE
);

-- Search profiles carry what v1.0 pricing called "resume profiles" (1/3/5):
-- target role set, locations, base resume and threshold. They also replace v1.0
-- candidate_preferences (titles, job types, salary). Limit enforced below.
-- Confirming a resume creates the first one (origin PROFILE), so recommendations
-- start without a form to fill in: amendment §9.1.
CREATE TABLE cp.search_profiles (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id     uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id       uuid NOT NULL,
  name             text NOT NULL,
  -- PROFILE: written from the confirmed profile and refreshed when it changes.
  -- USER: created or edited by the candidate, and never overwritten.
  origin           text NOT NULL DEFAULT 'USER' CHECK (origin IN ('USER', 'PROFILE')),
  role_categories  text[] NOT NULL CHECK (cardinality(role_categories) > 0),
  included_titles  text[] NOT NULL DEFAULT '{}',   -- titles switched on or off one by one (v1.0 §2.2)
  excluded_titles  text[] NOT NULL DEFAULT '{}',
  employment_types text[] NOT NULL DEFAULT '{}' CHECK (employment_types <@ ARRAY[
                     'FULL_TIME', 'PART_TIME', 'INTERNSHIP', 'CONTRACT', 'FREELANCE']),  -- empty = any
  salary_min       numeric(14, 2) CHECK (salary_min >= 0),
  salary_max       numeric(14, 2),
  salary_currency  char(3),
  salary_period    text CHECK (salary_period IN ('HOUR', 'MONTH', 'YEAR')),
  locations        jsonb NOT NULL DEFAULT '[]',   -- shape: amendment §5.3
  remote_scopes    text[] NOT NULL DEFAULT '{}',   -- values: amendment §5.2
  base_resume_id   uuid,
  min_match_score  smallint NOT NULL DEFAULT 70 CHECK (min_match_score BETWEEN 0 AND 100),
  archived_at      timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  UNIQUE (workspace_id, name),
  CHECK (salary_max IS NULL OR salary_min IS NULL OR salary_max >= salary_min),
  CHECK ((salary_min IS NULL AND salary_max IS NULL)
         OR (salary_currency IS NOT NULL AND salary_period IS NOT NULL)),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE,
  FOREIGN KEY (base_resume_id, workspace_id) REFERENCES cp.resume_documents (id, workspace_id)
    ON DELETE SET NULL (base_resume_id)
);
CREATE UNIQUE INDEX search_profiles_one_from_profile ON cp.search_profiles (workspace_id) WHERE origin = 'PROFILE';

CREATE TABLE cp.resume_variants (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id      uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id        uuid NOT NULL,
  job_id            uuid REFERENCES cp.jobs (id) ON DELETE SET NULL,
  source_resume_id  uuid,
  template_code     text NOT NULL CHECK (template_code IN ('ATS_CLASSIC', 'ATS_COMPACT')),
  content_json      jsonb NOT NULL,          -- every bullet carries claim keys
  status            text NOT NULL DEFAULT 'GENERATING'
                      CHECK (status IN ('GENERATING', 'READY', 'BLOCKED', 'FAILED')),
  pdf_storage_key   text,
  docx_storage_key  text,
  roundtrip_check   jsonb,                   -- Tika re-read of the rendered files
  prompt_version    text NOT NULL,
  model_id          text NOT NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE,
  FOREIGN KEY (source_resume_id, workspace_id) REFERENCES cp.resume_documents (id, workspace_id)
    ON DELETE SET NULL (source_resume_id),
  CHECK (status <> 'READY' OR (pdf_storage_key IS NOT NULL AND docx_storage_key IS NOT NULL))
);

CREATE TABLE cp.variant_claims (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id         uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  variant_id           uuid NOT NULL,
  claim_key            text NOT NULL,
  claim_text           text NOT NULL,
  evidence_refs        jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(evidence_refs) = 'array'),
  verification_status  text NOT NULL CHECK (verification_status IN ('SUPPORTED', 'UNSUPPORTED', 'NEEDS_REVIEW')),
  verifier_note        text,
  UNIQUE (variant_id, claim_key),
  FOREIGN KEY (variant_id, workspace_id) REFERENCES cp.resume_variants (id, workspace_id) ON DELETE CASCADE,
  CONSTRAINT supported_claim_needs_evidence
    CHECK (verification_status <> 'SUPPORTED' OR jsonb_array_length(evidence_refs) > 0)
);

CREATE TABLE cp.ats_analyses (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id      uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  variant_id        uuid NOT NULL,
  job_id            uuid REFERENCES cp.jobs (id) ON DELETE SET NULL,
  readiness_score   numeric(5, 2) NOT NULL CHECK (readiness_score BETWEEN 0 AND 100),
  findings          jsonb NOT NULL DEFAULT '[]',
  analyzer_version  text NOT NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (variant_id, workspace_id) REFERENCES cp.resume_variants (id, workspace_id) ON DELETE CASCADE
);

CREATE TABLE cp.cover_letters (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id    uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id      uuid NOT NULL,
  job_id          uuid REFERENCES cp.jobs (id) ON DELETE SET NULL,
  content_text    text NOT NULL,
  storage_key     text,
  prompt_version  text NOT NULL,
  model_id        text NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id) ON DELETE CASCADE
);


-- -----------------------------------------------------------------------------
-- 9. Imports and matching
-- -----------------------------------------------------------------------------
CREATE TABLE cp.job_imports (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id  uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  input_kind    text NOT NULL CHECK (input_kind IN ('ATS_URL', 'PASTED_TEXT')),
  input_url     text,
  status        text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'RESOLVED', 'NEEDS_TEXT', 'FAILED')),
  job_id        uuid REFERENCES cp.jobs (id) ON DELETE SET NULL,
  error         text,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  CHECK (input_kind <> 'ATS_URL' OR input_url IS NOT NULL)
);

-- match_explanations (v1.0) is folded into job_matches.explanation.
-- Ineligible jobs get no score: hard gates run before scoring.
CREATE TABLE cp.job_matches (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id       uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  search_profile_id  uuid NOT NULL,
  job_id             uuid NOT NULL REFERENCES cp.jobs (id) ON DELETE CASCADE,
  profile_version    integer NOT NULL,
  scoring_version    text NOT NULL,
  score              numeric(5, 2) CHECK (score BETWEEN 0 AND 100),
  category           text CHECK (category IN ('EXCELLENT', 'STRONG', 'GOOD', 'MODERATE', 'WEAK')),
  eligibility        jsonb NOT NULL,
  dimension_scores   jsonb NOT NULL DEFAULT '{}',
  explanation        jsonb,
  status             text NOT NULL CHECK (status IN ('ELIGIBLE', 'INELIGIBLE', 'DISMISSED', 'SAVED')),
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  UNIQUE (search_profile_id, job_id),
  FOREIGN KEY (search_profile_id, workspace_id) REFERENCES cp.search_profiles (id, workspace_id) ON DELETE CASCADE,
  CONSTRAINT ineligible_has_no_score CHECK ((status = 'INELIGIBLE') = (score IS NULL))
);
CREATE INDEX job_matches_listing ON cp.job_matches (workspace_id, status, score DESC);

CREATE TABLE cp.match_feedback (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id  uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  match_id      uuid NOT NULL,
  reason        text NOT NULL CHECK (reason IN (
                  'RELEVANT', 'NOT_RELEVANT', 'WRONG_LOCATION', 'WRONG_SENIORITY',
                  'WRONG_STACK', 'ALREADY_APPLIED', 'OTHER')),
  note          text,
  created_at    timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (match_id, workspace_id) REFERENCES cp.job_matches (id, workspace_id) ON DELETE CASCADE
);


-- -----------------------------------------------------------------------------
-- 10. Applications: three separate axes (v1.0 mixed them in one status list)
--     status              where the application is in OUR pipeline
--     submission_channel  how it reaches the employer
--     outcome_stage       what the employer did afterwards
-- -----------------------------------------------------------------------------
CREATE TABLE cp.applications (
  id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id          uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  profile_id            uuid NOT NULL,
  job_id                uuid NOT NULL REFERENCES cp.jobs (id),
  match_id              uuid,
  resume_variant_id     uuid,
  cover_letter_id       uuid,
  status                text NOT NULL DEFAULT 'DRAFT' CHECK (status IN (
                          'DRAFT', 'PREPARING', 'READY', 'AWAITING_USER_ACTION',
                          'SUBMISSION_QUEUED', 'SUBMITTED', 'SUBMISSION_UNKNOWN',
                          'FAILED', 'CANCELLED')),
  submission_channel    text NOT NULL DEFAULT 'USER_SELF_SUBMIT'
                          CHECK (submission_channel IN ('USER_SELF_SUBMIT', 'AUTHORIZED_API')),
  submission_evidence   text CHECK (submission_evidence IN ('API_CONFIRMED', 'USER_REPORTED')),
  outcome_stage         text NOT NULL DEFAULT 'NONE' CHECK (outcome_stage IN (
                          'NONE', 'AWAITING_RESPONSE', 'SHORTLISTED', 'INTERVIEW',
                          'OFFER_RECEIVED', 'REJECTED', 'WITHDRAWN')),
  action_required       text,
  apply_link_opened_at  timestamptz,
  submitted_at          timestamptz,
  outcome_updated_at    timestamptz,
  cancelled_at          timestamptz,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, workspace_id),
  -- No cascade: deleting a profile must not erase application history. Only
  -- cp.purge_workspace removes applications, through workspace_id.
  FOREIGN KEY (profile_id, workspace_id) REFERENCES cp.candidate_profiles (id, workspace_id),
  FOREIGN KEY (match_id, workspace_id) REFERENCES cp.job_matches (id, workspace_id) ON DELETE SET NULL (match_id),
  FOREIGN KEY (resume_variant_id, workspace_id) REFERENCES cp.resume_variants (id, workspace_id),
  FOREIGN KEY (cover_letter_id, workspace_id) REFERENCES cp.cover_letters (id, workspace_id),
  CONSTRAINT submitted_has_evidence
    CHECK ((status = 'SUBMITTED') = (submission_evidence IS NOT NULL AND submitted_at IS NOT NULL)),
  CONSTRAINT api_evidence_needs_api_channel
    CHECK (submission_evidence IS DISTINCT FROM 'API_CONFIRMED' OR submission_channel = 'AUTHORIZED_API'),
  CONSTRAINT queued_states_need_api_channel
    CHECK (submission_channel = 'AUTHORIZED_API' OR status NOT IN ('SUBMISSION_QUEUED', 'SUBMISSION_UNKNOWN')),
  CONSTRAINT outcome_only_after_submit
    CHECK (outcome_stage = 'NONE' OR status = 'SUBMITTED'),
  CONSTRAINT cancelled_has_timestamp
    CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL))
);
-- One live application per workspace and job; cancelling frees the slot.
CREATE UNIQUE INDEX applications_one_active_per_job
  ON cp.applications (workspace_id, job_id) WHERE status <> 'CANCELLED';
CREATE INDEX applications_outcome_checkins
  ON cp.applications (workspace_id, outcome_stage, outcome_updated_at) WHERE status = 'SUBMITTED';

CREATE TABLE cp.application_answers (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id       uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  application_id     uuid NOT NULL,
  question_key       text NOT NULL,
  question_text      text NOT NULL,
  category           text NOT NULL CHECK (category IN (
                       'CONTACT', 'EDUCATION', 'SKILLS', 'EXPERIENCE', 'WORK_AUTHORIZATION',
                       'SPONSORSHIP', 'SALARY', 'NOTICE_PERIOD', 'RELOCATION', 'EEO',
                       'LEGAL_DECLARATION', 'OTHER')),
  is_required        boolean NOT NULL DEFAULT false,
  answer_text        text,
  answer_source      text CHECK (answer_source IN ('PROFILE', 'APPROVED_ANSWER', 'USER_ENTERED', 'AI_SUGGESTED')),
  confirmed_by_user  boolean NOT NULL DEFAULT false,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  UNIQUE (application_id, question_key),
  FOREIGN KEY (application_id, workspace_id) REFERENCES cp.applications (id, workspace_id) ON DELETE CASCADE
);

-- One row per external submission attempt. The key sent to the employer is
-- application_id:attempt_no, so a corrected resubmission gets a new key while a
-- retry of the same attempt reuses it.
CREATE TABLE cp.application_attempts (
  id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id              uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  application_id            uuid NOT NULL,
  attempt_no                integer NOT NULL CHECK (attempt_no > 0),
  external_idempotency_key  text GENERATED ALWAYS AS (application_id::text || ':' || attempt_no::text) STORED,
  integration_id            uuid NOT NULL REFERENCES cp.employer_integrations (id),
  quota_date                date NOT NULL,     -- the usage_counters day the slot was reserved on
  status                    text NOT NULL DEFAULT 'IN_FLIGHT' CHECK (status IN (
                              'IN_FLIGHT', 'SUCCEEDED', 'FAILED', 'UNKNOWN',
                              'RECONCILED_SUCCESS', 'RECONCILED_FAILED')),
  http_status               integer,
  external_application_id   text,
  response_excerpt          text,              -- redacted; never contains the API key
  started_at                timestamptz NOT NULL DEFAULT now(),
  finished_at               timestamptz,
  UNIQUE (application_id, attempt_no),
  FOREIGN KEY (application_id, workspace_id) REFERENCES cp.applications (id, workspace_id) ON DELETE CASCADE,
  CHECK ((status = 'IN_FLIGHT') = (finished_at IS NULL))
);
-- No new attempt while one is in flight or unresolved.
CREATE UNIQUE INDEX application_attempts_one_open
  ON cp.application_attempts (application_id) WHERE status IN ('IN_FLIGHT', 'UNKNOWN');

CREATE TABLE cp.application_events (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id    uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  application_id  uuid NOT NULL,
  event_type      text NOT NULL DEFAULT 'STATE_CHANGE',
  from_status     text,
  to_status       text,
  from_outcome    text,
  to_outcome      text,
  actor_user_id   uuid REFERENCES cp.users (id),
  actor_kind      text NOT NULL CHECK (actor_kind IN ('USER', 'SYSTEM')),
  detail          jsonb NOT NULL DEFAULT '{}',
  created_at      timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (application_id, workspace_id) REFERENCES cp.applications (id, workspace_id) ON DELETE CASCADE
);
CREATE INDEX application_events_by_app ON cp.application_events (application_id, created_at);

CREATE TABLE cp.interview_briefs (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  workspace_id    uuid NOT NULL REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  application_id  uuid NOT NULL,
  content         jsonb NOT NULL,
  prompt_version  text NOT NULL,
  model_id        text NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (application_id, workspace_id) REFERENCES cp.applications (id, workspace_id) ON DELETE CASCADE
);


-- -----------------------------------------------------------------------------
-- 11. Operations: Postgres task queue, ShedLock, inbound webhooks
--     (replaces RabbitMQ + Redis + outbox for the MVP)
-- -----------------------------------------------------------------------------
CREATE TABLE cp.task_queue (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  queue         text NOT NULL CHECK (queue ~ '^(tenant|system)\.[a-z_]+$'),
  workspace_id  uuid REFERENCES cp.workspaces (id) ON DELETE CASCADE,
  payload       jsonb NOT NULL DEFAULT '{}',   -- ids and public identifiers only, never personal data
  dedupe_key    text,                          -- ids only as well; cp_system can read this column
  status        text NOT NULL DEFAULT 'READY' CHECK (status IN ('READY', 'RUNNING', 'DONE', 'DEAD')),
  priority      smallint NOT NULL DEFAULT 0,
  attempts      integer NOT NULL DEFAULT 0,
  max_attempts  integer NOT NULL DEFAULT 5 CHECK (max_attempts > 0),
  run_after     timestamptz NOT NULL DEFAULT now(),
  locked_by     text,
  locked_until  timestamptz,
  last_error    text,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  CHECK (queue NOT LIKE 'tenant.%' OR workspace_id IS NOT NULL),
  CHECK ((status = 'RUNNING') = (locked_by IS NOT NULL AND locked_until IS NOT NULL))
);
CREATE INDEX task_queue_ready   ON cp.task_queue (queue, priority DESC, run_after, id) WHERE status = 'READY';
CREATE INDEX task_queue_running ON cp.task_queue (queue, locked_until) WHERE status = 'RUNNING';
CREATE UNIQUE INDEX task_queue_dedupe ON cp.task_queue (queue, dedupe_key)
  WHERE dedupe_key IS NOT NULL AND status IN ('READY', 'RUNNING');

-- Claim up to p_limit tasks. tenant.* queues may only be claimed by cp_app,
-- system.* only by cp_system. Expired leases are re-claimed or dead-lettered.
CREATE FUNCTION cp.claim_tasks(p_queue text, p_worker text, p_limit integer DEFAULT 10,
                               p_lease interval DEFAULT interval '5 minutes')
RETURNS SETOF cp.task_queue
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
  IF p_queue LIKE 'tenant.%' AND NOT pg_has_role(session_user, 'cp_app', 'MEMBER') THEN
    RAISE EXCEPTION 'role % may not claim tenant queues', session_user USING ERRCODE = '42501';
  END IF;
  IF p_queue LIKE 'system.%' AND NOT pg_has_role(session_user, 'cp_system', 'MEMBER') THEN
    RAISE EXCEPTION 'role % may not claim system queues', session_user USING ERRCODE = '42501';
  END IF;

  UPDATE cp.task_queue
     SET status = 'DEAD', locked_by = NULL, locked_until = NULL,
         last_error = coalesce(last_error || ' | ', '') || 'lease expired on final attempt', updated_at = now()
   WHERE queue = p_queue AND status = 'RUNNING' AND locked_until < now() AND attempts >= max_attempts;

  RETURN QUERY
  UPDATE cp.task_queue t
     SET status = 'RUNNING', locked_by = p_worker, locked_until = now() + p_lease,
         attempts = t.attempts + 1, updated_at = now()
   WHERE t.id IN (
           SELECT q.id FROM cp.task_queue q
            WHERE q.queue = p_queue
              AND ((q.status = 'READY' AND q.run_after <= now())
                   OR (q.status = 'RUNNING' AND q.locked_until < now()))
            ORDER BY q.priority DESC, q.run_after, q.id
            FOR UPDATE SKIP LOCKED
            LIMIT p_limit)
  RETURNING t.*;
END $$;

CREATE FUNCTION cp.complete_task(p_id bigint, p_worker text) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
  UPDATE cp.task_queue SET status = 'DONE', locked_by = NULL, locked_until = NULL, updated_at = now()
   WHERE id = p_id AND status = 'RUNNING' AND locked_by = p_worker;
  RETURN FOUND;
END $$;

-- Failure: retry after p_retry_in while attempts remain, otherwise dead-letter.
CREATE FUNCTION cp.fail_task(p_id bigint, p_worker text, p_error text, p_retry_in interval DEFAULT NULL)
RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_status text;
BEGIN
  UPDATE cp.task_queue
     SET status = CASE WHEN p_retry_in IS NOT NULL AND attempts < max_attempts THEN 'READY' ELSE 'DEAD' END,
         run_after = CASE WHEN p_retry_in IS NOT NULL AND attempts < max_attempts THEN now() + p_retry_in ELSE run_after END,
         locked_by = NULL, locked_until = NULL, last_error = left(p_error, 2000), updated_at = now()
   WHERE id = p_id AND status = 'RUNNING' AND locked_by = p_worker
  RETURNING status INTO v_status;
  RETURN v_status;
END $$;

-- Rate limited (HTTP 429 + Retry-After): put back without spending an attempt.
CREATE FUNCTION cp.defer_task(p_id bigint, p_worker text, p_run_after timestamptz) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
  UPDATE cp.task_queue
     SET status = 'READY', run_after = p_run_after, attempts = greatest(attempts - 1, 0),
         locked_by = NULL, locked_until = NULL, updated_at = now()
   WHERE id = p_id AND status = 'RUNNING' AND locked_by = p_worker;
  RETURN FOUND;
END $$;

-- ShedLock JDBC provider table (lockProvider table name: cp.shedlock).
CREATE TABLE cp.shedlock (
  name        varchar(64) PRIMARY KEY,
  lock_until  timestamp NOT NULL,
  locked_at   timestamp NOT NULL,
  locked_by   varchar(255) NOT NULL
);

-- Svix-signed webhooks (Clerk, Resend) are deduplicated by their message id.
CREATE TABLE cp.inbound_webhooks (
  provider      text NOT NULL CHECK (provider IN ('CLERK', 'RESEND', 'BILLING')),
  event_id      text NOT NULL,
  event_type    text NOT NULL,
  status        text NOT NULL DEFAULT 'RECEIVED' CHECK (status IN ('RECEIVED', 'PROCESSED', 'FAILED')),
  received_at   timestamptz NOT NULL DEFAULT now(),
  processed_at  timestamptz,
  PRIMARY KEY (provider, event_id)
);


-- Retention for operational rows (v1.0 §14.3). Nobody else may delete from these
-- tables. p_keep must outlast every webhook provider's retry window, because the
-- inbound_webhooks row is what makes a repeated delivery harmless.
-- Expired idempotency_keys are tenant data: cp_app deletes them per workspace.
CREATE FUNCTION cp.prune_operations(p_keep interval DEFAULT interval '30 days') RETURNS bigint
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_tasks bigint; v_hooks bigint;
BEGIN
  IF p_keep IS NULL OR p_keep < interval '7 days' THEN
    RAISE EXCEPTION 'operational rows must be kept for at least 7 days' USING ERRCODE = '22023';
  END IF;
  DELETE FROM cp.task_queue WHERE status IN ('DONE', 'DEAD') AND updated_at < now() - p_keep;
  GET DIAGNOSTICS v_tasks = ROW_COUNT;
  DELETE FROM cp.inbound_webhooks WHERE status = 'PROCESSED' AND received_at < now() - p_keep;
  GET DIAGNOSTICS v_hooks = ROW_COUNT;
  RETURN v_tasks + v_hooks;
END $$;


-- -----------------------------------------------------------------------------
-- 12. Entitlements, quota, usage and plan changes
--     (the quota functions are invoker functions: they run under RLS)
-- -----------------------------------------------------------------------------
CREATE FUNCTION cp.workspace_entitlement(p_entitlement text) RETURNS integer
LANGUAGE sql STABLE
AS $$
  SELECT pe.value
    FROM cp.workspaces w
    JOIN cp.plan_entitlements pe ON pe.plan_code = w.plan_code AND pe.entitlement = p_entitlement
   WHERE w.id = cp.current_workspace_id()
$$;

-- Reserve one authorized-API submission slot for the workspace-local day.
-- Limit = min(plan entitlement, user setting, platform ceiling 50); 0 when the
-- user has not enabled API submission or has paused automation.
-- One conditional UPDATE: concurrent workers cannot exceed the limit.
CREATE FUNCTION cp.reserve_api_submission(p_usage_date date) RETURNS boolean
LANGUAGE plpgsql
AS $$
DECLARE
  v_ws uuid := cp.current_workspace_id();
  v_policy_limit integer;
  v_limit integer;
  v_ok boolean;
BEGIN
  IF v_ws IS NULL THEN
    RAISE EXCEPTION 'workspace context is not set' USING ERRCODE = '42501';
  END IF;
  SELECT CASE WHEN ap.api_submission_enabled AND NOT ap.paused THEN ap.daily_api_submission_limit ELSE 0 END
    INTO v_policy_limit
    FROM cp.automation_policies ap WHERE ap.workspace_id = v_ws;
  -- LEAST ignores NULLs, so every input is coalesced to 0 (fail closed).
  v_limit := LEAST(coalesce(cp.workspace_entitlement('API_SUBMISSIONS_PER_DAY'), 0),
                   coalesce(v_policy_limit, 0),
                   50);

  INSERT INTO cp.usage_counters (workspace_id, usage_date) VALUES (v_ws, p_usage_date)
  ON CONFLICT DO NOTHING;

  UPDATE cp.usage_counters
     SET api_submissions_reserved = api_submissions_reserved + 1, updated_at = now()
   WHERE workspace_id = v_ws AND usage_date = p_usage_date
     AND api_submissions_reserved + api_submissions_confirmed < v_limit
  RETURNING true INTO v_ok;
  RETURN coalesce(v_ok, false);
END $$;

-- CONFIRMED: reserved -1, confirmed +1.  RELEASED (definitive failure, cancel,
-- reconciled as not received): reserved -1.  An UNKNOWN attempt holds its slot
-- until reconciliation settles it on the attempt's quota_date.
CREATE FUNCTION cp.settle_api_submission(p_usage_date date, p_outcome text) RETURNS void
LANGUAGE plpgsql
AS $$
BEGIN
  IF p_outcome IS NULL OR p_outcome NOT IN ('CONFIRMED', 'RELEASED') THEN
    RAISE EXCEPTION 'outcome must be CONFIRMED or RELEASED' USING ERRCODE = '22023';
  END IF;
  UPDATE cp.usage_counters
     SET api_submissions_reserved  = api_submissions_reserved - 1,
         api_submissions_confirmed = api_submissions_confirmed + CASE WHEN p_outcome = 'CONFIRMED' THEN 1 ELSE 0 END,
         updated_at = now()
   WHERE workspace_id = cp.current_workspace_id() AND usage_date = p_usage_date
     AND api_submissions_reserved > 0;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'no reserved submission slot on %', p_usage_date USING ERRCODE = 'CPQ02';
  END IF;
END $$;

-- Other daily counters: same conditional-UPDATE pattern, limit from the plan.
CREATE FUNCTION cp.try_increment_usage(p_usage_date date, p_counter text) RETURNS boolean
LANGUAGE plpgsql
AS $$
DECLARE
  v_ws uuid := cp.current_workspace_id();
  v_key text;
  v_limit integer;
  v_ok boolean;
BEGIN
  IF v_ws IS NULL THEN
    RAISE EXCEPTION 'workspace context is not set' USING ERRCODE = '42501';
  END IF;
  v_key := CASE p_counter
             WHEN 'kits_prepared'             THEN 'KITS_PER_DAY'
             WHEN 'variants_generated'        THEN 'VARIANTS_PER_DAY'
             WHEN 'imports_created'           THEN 'IMPORTS_PER_DAY'
             WHEN 'self_submissions_reported' THEN NULL
             ELSE 'UNKNOWN'
           END;
  IF v_key = 'UNKNOWN' THEN
    RAISE EXCEPTION 'unknown usage counter %', p_counter USING ERRCODE = '22023';
  END IF;
  v_limit := CASE WHEN v_key IS NULL THEN 2147483647
                  ELSE coalesce(cp.workspace_entitlement(v_key), 0) END;

  INSERT INTO cp.usage_counters (workspace_id, usage_date) VALUES (v_ws, p_usage_date)
  ON CONFLICT DO NOTHING;

  EXECUTE format(
    'UPDATE cp.usage_counters SET %1$I = %1$I + 1, updated_at = now()
      WHERE workspace_id = $1 AND usage_date = $2 AND %1$I < $3 RETURNING true', p_counter)
    INTO v_ok USING v_ws, p_usage_date, v_limit;
  RETURN coalesce(v_ok, false);
END $$;

-- Search-profile limit (1/3/5 by plan). Runs as the caller, so it counts only
-- rows RLS lets the caller see; the advisory lock serialises concurrent inserts.
CREATE FUNCTION cp.enforce_search_profile_limit() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE v_max integer; v_count integer;
BEGIN
  IF NEW.archived_at IS NOT NULL THEN
    RETURN NEW;
  END IF;
  IF TG_OP = 'UPDATE' AND OLD.archived_at IS NULL THEN
    RETURN NEW;
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('cp.search_profiles:' || NEW.workspace_id::text, 0));
  v_max := cp.workspace_entitlement('SEARCH_PROFILES_MAX');
  IF v_max IS NULL THEN
    RAISE EXCEPTION 'no SEARCH_PROFILES_MAX entitlement in the current workspace context' USING ERRCODE = '42501';
  END IF;
  SELECT count(*) INTO v_count FROM cp.search_profiles
   WHERE workspace_id = NEW.workspace_id AND archived_at IS NULL AND id <> NEW.id;
  IF v_count >= v_max THEN
    RAISE EXCEPTION 'plan allows % active search profiles', v_max USING ERRCODE = 'CPQ01';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER search_profiles_limit
  BEFORE INSERT OR UPDATE OF archived_at ON cp.search_profiles
  FOR EACH ROW EXECUTE FUNCTION cp.enforce_search_profile_limit();

-- A workspace's plan changes in exactly two ways: a recorded billing webhook, or
-- a platform admin. cp_app has no UPDATE on workspaces.plan_code and no write on
-- subscriptions, so an ordinary API bug cannot hand out a paid plan.
--
-- The webhook handler verifies the signature, inserts the inbound_webhooks row,
-- sets the workspace context from the checkout metadata, then calls this.
-- Returns APPLIED, DUPLICATE (event already processed) or STALE (a newer event
-- for this subscription was applied first).
CREATE FUNCTION cp.apply_billing_event(
  p_event_id text, p_event_at timestamptz, p_provider text, p_provider_subscription_id text,
  p_plan_code text, p_status text, p_current_period_end timestamptz DEFAULT NULL)
RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_ws uuid := cp.current_workspace_id();
  v_sub uuid; v_old text; v_new text;
BEGIN
  SELECT plan_code INTO v_old FROM cp.workspaces WHERE id = v_ws FOR UPDATE;
  IF v_old IS NULL THEN
    RAISE EXCEPTION 'workspace context is not set' USING ERRCODE = '42501';
  END IF;

  UPDATE cp.inbound_webhooks SET status = 'PROCESSED', processed_at = now()
   WHERE provider = 'BILLING' AND event_id = p_event_id AND status <> 'PROCESSED';
  IF NOT FOUND THEN
    IF EXISTS (SELECT 1 FROM cp.inbound_webhooks WHERE provider = 'BILLING' AND event_id = p_event_id) THEN
      RETURN 'DUPLICATE';
    END IF;
    RAISE EXCEPTION 'billing event % was never recorded', p_event_id USING ERRCODE = '22023';
  END IF;

  INSERT INTO cp.subscriptions AS s
    (workspace_id, plan_code, provider, provider_subscription_id, status, current_period_end, last_event_at)
  VALUES (v_ws, p_plan_code, p_provider, p_provider_subscription_id, p_status, p_current_period_end, p_event_at)
  ON CONFLICT (provider_subscription_id) DO UPDATE
    SET plan_code = EXCLUDED.plan_code, status = EXCLUDED.status,
        current_period_end = EXCLUDED.current_period_end, last_event_at = EXCLUDED.last_event_at, updated_at = now()
    WHERE s.last_event_at <= EXCLUDED.last_event_at
  RETURNING s.id INTO v_sub;
  IF v_sub IS NULL THEN
    RETURN 'STALE';
  END IF;

  -- The newest subscription that still entitles the workspace wins; none = FREE.
  SELECT plan_code INTO v_new FROM cp.subscriptions
   WHERE workspace_id = v_ws AND status IN ('TRIALING', 'ACTIVE', 'PAST_DUE')
   ORDER BY last_event_at DESC LIMIT 1;
  v_new := coalesce(v_new, 'FREE');
  UPDATE cp.workspaces SET plan_code = v_new WHERE id = v_ws;
  INSERT INTO cp.audit_logs (workspace_id, action, target_type, target_id, detail)
  VALUES (v_ws, 'SUBSCRIPTION_CHANGED', 'subscriptions', v_sub::text,
          jsonb_build_object('event_id', p_event_id, 'status', p_status, 'plan_from', v_old, 'plan_to', v_new));
  RETURN 'APPLIED';
END $$;

-- Pilot grants and support corrections. A later billing event recomputes the plan.
CREATE FUNCTION cp.admin_set_workspace_plan(p_workspace_id uuid, p_plan_code text, p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE v_old text;
BEGIN
  IF NOT cp.is_platform_admin() THEN
    RAISE EXCEPTION 'only a platform admin may change a plan' USING ERRCODE = '42501';
  END IF;
  IF coalesce(btrim(p_reason), '') = '' THEN
    RAISE EXCEPTION 'a reason is required' USING ERRCODE = '22023';
  END IF;
  SELECT plan_code INTO v_old FROM cp.workspaces WHERE id = p_workspace_id FOR UPDATE;
  IF v_old IS NULL THEN
    RAISE EXCEPTION 'workspace not found' USING ERRCODE = '22023';
  END IF;
  UPDATE cp.workspaces SET plan_code = p_plan_code WHERE id = p_workspace_id;
  INSERT INTO cp.admin_audit_logs (admin_user_id, action, target_type, target_id, detail)
  VALUES (cp.current_user_id(), 'SET_WORKSPACE_PLAN', 'workspaces', p_workspace_id::text,
          jsonb_build_object('plan_from', v_old, 'plan_to', p_plan_code, 'reason', p_reason));
END $$;


-- -----------------------------------------------------------------------------
-- 13. Application state machine (enforced in the database as well as the API)
-- -----------------------------------------------------------------------------
CREATE FUNCTION cp.application_transition_allowed(p_from text, p_to text, p_evidence text)
RETURNS boolean
LANGUAGE sql IMMUTABLE
AS $$
  SELECT CASE
    WHEN p_to = 'SUBMITTED' AND p_evidence = 'API_CONFIRMED'
      THEN p_from IN ('SUBMISSION_QUEUED', 'SUBMISSION_UNKNOWN')
    WHEN p_to = 'SUBMITTED' AND p_evidence = 'USER_REPORTED'
      THEN p_from IN ('DRAFT', 'PREPARING', 'READY', 'AWAITING_USER_ACTION', 'FAILED', 'SUBMISSION_UNKNOWN')
    WHEN p_to = 'SUBMITTED'
      THEN false
    ELSE (p_from || '>' || p_to) = ANY (ARRAY[
      'DRAFT>PREPARING', 'DRAFT>CANCELLED',
      'PREPARING>READY', 'PREPARING>AWAITING_USER_ACTION', 'PREPARING>FAILED', 'PREPARING>CANCELLED',
      'READY>PREPARING', 'READY>AWAITING_USER_ACTION', 'READY>SUBMISSION_QUEUED', 'READY>CANCELLED',
      'AWAITING_USER_ACTION>PREPARING', 'AWAITING_USER_ACTION>READY', 'AWAITING_USER_ACTION>CANCELLED',
      'SUBMISSION_QUEUED>SUBMISSION_UNKNOWN', 'SUBMISSION_QUEUED>FAILED',
      'SUBMISSION_QUEUED>AWAITING_USER_ACTION', 'SUBMISSION_QUEUED>CANCELLED',
      'SUBMISSION_UNKNOWN>FAILED',
      'FAILED>PREPARING', 'FAILED>READY', 'FAILED>CANCELLED'])
  END
$$;

CREATE FUNCTION cp.applications_guard() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NEW.status NOT IN ('DRAFT', 'PREPARING', 'SUBMITTED') THEN
      RAISE EXCEPTION 'a new application starts as DRAFT, PREPARING or self-reported SUBMITTED, not %', NEW.status
        USING ERRCODE = 'CPS01';
    END IF;
    IF NEW.status = 'SUBMITTED' AND NEW.submission_evidence IS DISTINCT FROM 'USER_REPORTED' THEN
      RAISE EXCEPTION 'an application recorded as already submitted must be USER_REPORTED' USING ERRCODE = 'CPS01';
    END IF;
  ELSIF NEW.status IS DISTINCT FROM OLD.status THEN
    IF NOT cp.application_transition_allowed(OLD.status, NEW.status, NEW.submission_evidence) THEN
      RAISE EXCEPTION 'illegal application transition % -> % (evidence %)', OLD.status, NEW.status,
        coalesce(NEW.submission_evidence, 'none') USING ERRCODE = 'CPS01';
    END IF;
    -- Leaving the submission states for anything but SUBMITTED frees the job for a
    -- new application, so every attempt must first be known to have failed.
    -- Otherwise the employer could receive the same application twice.
    IF OLD.status IN ('SUBMISSION_QUEUED', 'SUBMISSION_UNKNOWN')
       AND NEW.status NOT IN ('SUBMISSION_UNKNOWN', 'SUBMITTED')
       AND EXISTS (SELECT 1 FROM cp.application_attempts t
                    WHERE t.application_id = NEW.id AND t.status NOT IN ('FAILED', 'RECONCILED_FAILED')) THEN
      RAISE EXCEPTION 'application has a submission attempt that did not definitively fail' USING ERRCODE = 'CPS04';
    END IF;
    IF NEW.status = 'SUBMITTED' AND NEW.submission_evidence = 'API_CONFIRMED'
       AND NOT EXISTS (SELECT 1 FROM cp.application_attempts t
                        WHERE t.application_id = NEW.id AND t.status IN ('SUCCEEDED', 'RECONCILED_SUCCESS')) THEN
      RAISE EXCEPTION 'API_CONFIRMED needs a successful submission attempt' USING ERRCODE = 'CPS04';
    END IF;
  ELSIF OLD.status = 'SUBMITTED' AND NEW.submission_evidence IS DISTINCT FROM OLD.submission_evidence THEN
    RAISE EXCEPTION 'submission evidence cannot change after submission' USING ERRCODE = 'CPS01';
  END IF;

  IF NEW.status = 'SUBMITTED' AND (TG_OP = 'INSERT' OR OLD.status <> 'SUBMITTED') THEN
    NEW.submitted_at := coalesce(NEW.submitted_at, now());
    IF NEW.outcome_stage = 'NONE' THEN
      NEW.outcome_stage := 'AWAITING_RESPONSE';
    END IF;
  END IF;
  IF NEW.status = 'CANCELLED' AND (TG_OP = 'INSERT' OR OLD.status <> 'CANCELLED') THEN
    NEW.cancelled_at := now();
  END IF;
  IF TG_OP = 'INSERT' OR NEW.outcome_stage IS DISTINCT FROM OLD.outcome_stage THEN
    IF NEW.outcome_stage <> 'NONE' THEN
      NEW.outcome_updated_at := now();
    END IF;
  END IF;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER applications_guard
  BEFORE INSERT OR UPDATE ON cp.applications
  FOR EACH ROW EXECUTE FUNCTION cp.applications_guard();

CREATE FUNCTION cp.applications_log_event() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF TG_OP = 'INSERT'
     OR NEW.status IS DISTINCT FROM OLD.status
     OR NEW.outcome_stage IS DISTINCT FROM OLD.outcome_stage THEN
    INSERT INTO cp.application_events
      (workspace_id, application_id, from_status, to_status, from_outcome, to_outcome, actor_user_id, actor_kind)
    VALUES
      (NEW.workspace_id, NEW.id,
       CASE WHEN TG_OP = 'UPDATE' THEN OLD.status END, NEW.status,
       CASE WHEN TG_OP = 'UPDATE' THEN OLD.outcome_stage END, NEW.outcome_stage,
       cp.current_user_id(),
       CASE WHEN cp.current_user_id() IS NULL THEN 'SYSTEM' ELSE 'USER' END);
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER applications_log_event
  AFTER INSERT OR UPDATE ON cp.applications
  FOR EACH ROW EXECUTE FUNCTION cp.applications_log_event();

-- Submission gates (v1.0 §5.8 and §9.2). One function holds every rule except the
-- daily quota, which cp.reserve_api_submission checks and reserves atomically.
-- The API returns this list as the preflight result; the two triggers below make
-- the same rules binding. An empty array means the application may be submitted.
CREATE FUNCTION cp.submission_blockers(p_application_id uuid) RETURNS text[]
LANGUAGE sql STABLE
AS $$
  SELECT CASE WHEN a.id IS NULL THEN ARRAY['APPLICATION_NOT_FOUND'] ELSE array_remove(ARRAY[
    CASE WHEN a.submission_channel <> 'AUTHORIZED_API' THEN 'CHANNEL_NOT_API' END,

    CASE WHEN NOT EXISTS (
      SELECT 1 FROM cp.jobs j
       WHERE j.id = a.job_id AND j.is_active AND (j.expires_at IS NULL OR j.expires_at > now()))
      THEN 'JOB_CLOSED' END,

    CASE WHEN NOT EXISTS (
      SELECT 1 FROM cp.jobs j
        JOIN cp.job_sources s ON s.id = j.source_id
        JOIN cp.employer_integrations i ON i.board_id = j.board_id
       WHERE j.id = a.job_id
         AND s.is_active AND s.submission_mode = 'AUTHORIZED_API_PER_EMPLOYER'
         AND i.status = 'ACTIVE' AND (i.expires_at IS NULL OR i.expires_at > now())
         AND 'SUBMIT_APPLICATION' = ANY (i.scopes))
      THEN 'SOURCE_NOT_AUTHORIZED' END,

    CASE WHEN NOT EXISTS (
      SELECT 1 FROM cp.job_matches m
       WHERE m.id = a.match_id AND m.job_id = a.job_id AND m.status IN ('ELIGIBLE', 'SAVED'))
      THEN 'NOT_ELIGIBLE' END,

    CASE WHEN NOT EXISTS (
      SELECT 1 FROM cp.resume_variants v
       WHERE v.id = a.resume_variant_id AND v.job_id = a.job_id AND v.status = 'READY')
      THEN 'RESUME_NOT_VERIFIED' END,

    -- v1.0 §9.3. Declarations always need the candidate's own confirmation on this
    -- application. Profile facts may answer only the four factual categories.
    CASE WHEN EXISTS (
      SELECT 1 FROM cp.application_answers q
       WHERE q.application_id = a.id
         AND CASE
               WHEN coalesce(btrim(q.answer_text), '') = '' THEN q.is_required
               WHEN q.confirmed_by_user THEN false
               WHEN q.category IN ('EEO', 'LEGAL_DECLARATION') THEN true
               WHEN q.answer_source IN ('APPROVED_ANSWER', 'USER_ENTERED') THEN false
               WHEN q.answer_source = 'PROFILE' THEN q.category NOT IN ('CONTACT', 'EDUCATION', 'SKILLS', 'EXPERIENCE')
               ELSE true
             END)
      THEN 'ANSWERS_NEED_REVIEW' END,

    -- Latest consent record wins; a tie counts as withdrawn.
    CASE WHEN NOT coalesce((
      SELECT c.granted FROM cp.consents c
       WHERE c.workspace_id = a.workspace_id AND c.consent_type = 'API_SUBMISSION'
       ORDER BY c.recorded_at DESC, c.granted LIMIT 1), false)
      THEN 'CONSENT_MISSING' END,

    CASE WHEN NOT EXISTS (
      SELECT 1 FROM cp.automation_policies p
       WHERE p.workspace_id = a.workspace_id AND p.api_submission_enabled AND NOT p.paused)
      THEN 'AUTOMATION_OFF' END
  ], NULL) END
  FROM (SELECT 1) AS one LEFT JOIN cp.applications a ON a.id = p_application_id
$$;

-- AFTER, so the gates see the row as updated and the CHECK constraints run first.
CREATE FUNCTION cp.enforce_queue_gates() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE v_blockers text[] := cp.submission_blockers(NEW.id);
BEGIN
  IF cardinality(v_blockers) > 0 THEN
    RAISE EXCEPTION 'submission blocked: %', array_to_string(v_blockers, ', ') USING ERRCODE = 'CPS03';
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER applications_queue_gates
  AFTER UPDATE OF status ON cp.applications
  FOR EACH ROW WHEN (NEW.status = 'SUBMISSION_QUEUED' AND OLD.status <> 'SUBMISSION_QUEUED')
  EXECUTE FUNCTION cp.enforce_queue_gates();

-- Checked again when the attempt is recorded, just before the external call, so a
-- permission or consent withdrawn while the task waited still stops it.
-- FOR SHARE makes a concurrent cancel wait and then see this attempt.
CREATE FUNCTION cp.enforce_attempt_gates() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE v_status text; v_job uuid; v_blockers text[];
BEGIN
  SELECT status, job_id INTO v_status, v_job
    FROM cp.applications WHERE id = NEW.application_id FOR SHARE;
  IF v_status IS DISTINCT FROM 'SUBMISSION_QUEUED' THEN
    RAISE EXCEPTION 'submission blocked: application is %, not SUBMISSION_QUEUED', coalesce(v_status, 'not visible')
      USING ERRCODE = 'CPS03';
  END IF;
  v_blockers := cp.submission_blockers(NEW.application_id);
  IF NOT EXISTS (SELECT 1 FROM cp.employer_integrations i JOIN cp.jobs j ON j.board_id = i.board_id
                  WHERE i.id = NEW.integration_id AND i.status = 'ACTIVE' AND j.id = v_job) THEN
    v_blockers := v_blockers || 'WRONG_INTEGRATION'::text;
  END IF;
  IF cardinality(v_blockers) > 0 THEN
    RAISE EXCEPTION 'submission blocked: %', array_to_string(v_blockers, ', ') USING ERRCODE = 'CPS03';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER application_attempts_gates
  BEFORE INSERT ON cp.application_attempts
  FOR EACH ROW EXECUTE FUNCTION cp.enforce_attempt_gates();

-- Claim verification (v1.0 §7.5): a variant becomes READY only when it has claims
-- and every one is SUPPORTED, and its content is then fixed. To change it, move it
-- back to GENERATING or create a new variant.
CREATE FUNCTION cp.enforce_variant_claims() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND OLD.status = 'READY' THEN
    IF (NEW.content_json, NEW.pdf_storage_key, NEW.docx_storage_key)
       IS DISTINCT FROM (OLD.content_json, OLD.pdf_storage_key, OLD.docx_storage_key) THEN
      RAISE EXCEPTION 'a READY variant cannot be edited' USING ERRCODE = 'CPS02';
    END IF;
  ELSIF NOT EXISTS (SELECT 1 FROM cp.variant_claims c WHERE c.variant_id = NEW.id)
     OR EXISTS (SELECT 1 FROM cp.variant_claims c
                 WHERE c.variant_id = NEW.id AND c.verification_status <> 'SUPPORTED') THEN
    RAISE EXCEPTION 'a variant needs claims, all SUPPORTED, before it is READY' USING ERRCODE = 'CPS02';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER resume_variants_claims
  BEFORE INSERT OR UPDATE ON cp.resume_variants
  FOR EACH ROW WHEN (NEW.status = 'READY') EXECUTE FUNCTION cp.enforce_variant_claims();

-- FOR SHARE: a claim written while the variant is becoming READY is not missed.
CREATE FUNCTION cp.enforce_claims_of_ready_variant() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE v_status text;
BEGIN
  SELECT status INTO v_status FROM cp.resume_variants WHERE id = NEW.variant_id FOR SHARE;
  IF v_status = 'READY' THEN
    RAISE EXCEPTION 'the claims of a READY variant cannot change' USING ERRCODE = 'CPS02';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER variant_claims_locked
  BEFORE INSERT OR UPDATE ON cp.variant_claims
  FOR EACH ROW EXECUTE FUNCTION cp.enforce_claims_of_ready_variant();

-- NO_RESPONSE is derived, not stored: 30 days awaiting (a hypothesis; tune it).
CREATE VIEW cp.application_overview WITH (security_invoker = true) AS
SELECT a.id, a.workspace_id, a.job_id, j.title, j.company_name,
       a.status, a.submission_channel, a.submission_evidence, a.outcome_stage,
       CASE WHEN a.outcome_stage = 'AWAITING_RESPONSE'
             AND a.outcome_updated_at < now() - interval '30 days'
            THEN 'NO_RESPONSE' ELSE a.outcome_stage END AS outcome_display,
       a.submitted_at, a.updated_at
  FROM cp.applications a
  JOIN cp.jobs j ON j.id = a.job_id;

-- The candidate's recommended jobs: one row per job, from its best match. The
-- page and the emails read this view, so they cannot disagree. Sort by score.
-- is_outdated: the profile changed after this match was scored.
CREATE VIEW cp.recommended_jobs WITH (security_invoker = true) AS
SELECT DISTINCT ON (m.workspace_id, m.job_id)
       m.workspace_id, m.job_id, m.id AS match_id, m.search_profile_id,
       j.title, j.company_name, j.location_data, j.application_url, j.published_at,
       m.score, m.category, m.explanation, m.status = 'SAVED' AS is_saved,
       m.profile_version < p.profile_version AS is_outdated
  FROM cp.job_matches m
  JOIN cp.search_profiles s ON s.id = m.search_profile_id
  JOIN cp.candidate_profiles p ON p.id = s.profile_id
  JOIN cp.jobs j ON j.id = m.job_id
 WHERE p.confirmed_at IS NOT NULL
   AND s.archived_at IS NULL
   AND m.status IN ('ELIGIBLE', 'SAVED')
   AND m.score >= s.min_match_score
   AND j.is_active AND (j.expires_at IS NULL OR j.expires_at > now())
   AND j.duplicate_of_job_id IS NULL
   AND j.fraud_signals = '[]'
   AND NOT EXISTS (SELECT 1 FROM cp.job_matches d      -- dismissed in any search
                    WHERE d.workspace_id = m.workspace_id AND d.job_id = m.job_id AND d.status = 'DISMISSED')
   AND NOT EXISTS (SELECT 1 FROM cp.applications a     -- already in the application tracker
                    WHERE a.workspace_id = m.workspace_id AND a.job_id = m.job_id AND a.status <> 'CANCELLED')
 ORDER BY m.workspace_id, m.job_id, m.score DESC, m.id;


-- -----------------------------------------------------------------------------
-- 14. Row-level security
-- -----------------------------------------------------------------------------
-- 14a. Tenant data: ENABLE + FORCE, one isolation policy each.
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY[
    'subscriptions', 'consents', 'automation_policies', 'usage_counters', 'idempotency_keys',
    'daily_reports', 'notification_logs', 'audit_logs',
    'candidate_profiles', 'candidate_profile_versions', 'candidate_skills', 'candidate_experiences', 'candidate_projects',
    'candidate_education', 'candidate_certifications', 'approved_answers',
    'resume_documents', 'resume_parses', 'search_profiles', 'resume_variants', 'variant_claims',
    'ats_analyses', 'cover_letters', 'job_imports', 'job_matches', 'match_feedback',
    'applications', 'application_answers', 'application_attempts', 'application_events',
    'interview_briefs']
  LOOP
    EXECUTE format('ALTER TABLE cp.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE cp.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format(
      'CREATE POLICY tenant_isolation ON cp.%I TO cp_app
         USING (workspace_id = (SELECT cp.current_workspace_id()))
         WITH CHECK (workspace_id = (SELECT cp.current_workspace_id()))', t);
  END LOOP;
END $$;

-- cp.apply_billing_event runs as cp_owner, and FORCE applies to the owner too: it
-- needs its own policies, limited to the workspace in context.
CREATE POLICY billing_function ON cp.subscriptions TO cp_owner
  USING (workspace_id = (SELECT cp.current_workspace_id()))
  WITH CHECK (workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY billing_function ON cp.audit_logs FOR INSERT TO cp_owner
  WITH CHECK (workspace_id = (SELECT cp.current_workspace_id()));

-- 14b. Identity tables: reached by owner-run functions, so RLS is not forced.
ALTER TABLE cp.users ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.workspaces ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.workspace_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.platform_admins ENABLE ROW LEVEL SECURITY;   -- no policies: cp_app has no path
ALTER TABLE cp.task_queue ENABLE ROW LEVEL SECURITY;

CREATE POLICY own_user ON cp.users FOR SELECT TO cp_app
  USING (id = (SELECT cp.current_user_id()));
CREATE POLICY own_workspace_read ON cp.workspaces FOR SELECT TO cp_app
  USING (id = (SELECT cp.current_workspace_id()));
CREATE POLICY own_workspace_update ON cp.workspaces FOR UPDATE TO cp_app
  USING (id = (SELECT cp.current_workspace_id()))
  WITH CHECK (id = (SELECT cp.current_workspace_id()));
CREATE POLICY own_memberships ON cp.workspace_members FOR SELECT TO cp_app
  USING (workspace_id = (SELECT cp.current_workspace_id()));

CREATE POLICY app_read_own_tasks ON cp.task_queue FOR SELECT TO cp_app
  USING (workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY app_enqueue_own_tasks ON cp.task_queue FOR INSERT TO cp_app
  WITH CHECK (workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY system_enqueue ON cp.task_queue FOR INSERT TO cp_system
  WITH CHECK (true);
CREATE POLICY system_dedupe ON cp.task_queue FOR SELECT TO cp_system
  USING (true);   -- three columns only: see the grant in section 15

-- 14c. Shared registry: everyone reads; only platform admins write (through cp_app).
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['plans', 'plan_entitlements', 'job_sources', 'companies',
                           'company_boards', 'employer_integrations']
  LOOP
    EXECUTE format('ALTER TABLE cp.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY registry_read ON cp.%I FOR SELECT TO cp_app, cp_system USING (true)', t);
    EXECUTE format('CREATE POLICY registry_admin_insert ON cp.%I FOR INSERT TO cp_app
                      WITH CHECK ((SELECT cp.is_platform_admin()))', t);
    EXECUTE format('CREATE POLICY registry_admin_update ON cp.%I FOR UPDATE TO cp_app
                      USING ((SELECT cp.is_platform_admin())) WITH CHECK ((SELECT cp.is_platform_admin()))', t);
    EXECUTE format('CREATE POLICY registry_admin_delete ON cp.%I FOR DELETE TO cp_app
                      USING ((SELECT cp.is_platform_admin()))', t);
  END LOOP;
END $$;
CREATE POLICY system_writes_companies ON cp.companies FOR ALL TO cp_system USING (true) WITH CHECK (true);
CREATE POLICY system_updates_board_stats ON cp.company_boards FOR UPDATE TO cp_system USING (true) WITH CHECK (true);

-- 14d. Jobs: shared rows readable by all tenants; private imports by their owner only.
ALTER TABLE cp.jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.jobs FORCE ROW LEVEL SECURITY;
CREATE POLICY jobs_app_read ON cp.jobs FOR SELECT TO cp_app
  USING (owner_workspace_id IS NULL OR owner_workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY jobs_app_insert ON cp.jobs FOR INSERT TO cp_app
  WITH CHECK (owner_workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY jobs_app_update ON cp.jobs FOR UPDATE TO cp_app
  USING (owner_workspace_id = (SELECT cp.current_workspace_id()))
  WITH CHECK (owner_workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY jobs_app_delete ON cp.jobs FOR DELETE TO cp_app
  USING (owner_workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY jobs_system_shared_only ON cp.jobs TO cp_system
  USING (owner_workspace_id IS NULL) WITH CHECK (owner_workspace_id IS NULL);

-- 14e. AI task runs: tenant rows for cp_app, shared rows for cp_system.
ALTER TABLE cp.ai_task_runs ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.ai_task_runs FORCE ROW LEVEL SECURITY;
CREATE POLICY ai_runs_tenant ON cp.ai_task_runs TO cp_app
  USING (workspace_id = (SELECT cp.current_workspace_id()))
  WITH CHECK (workspace_id = (SELECT cp.current_workspace_id()));
CREATE POLICY ai_runs_shared ON cp.ai_task_runs TO cp_system
  USING (workspace_id IS NULL) WITH CHECK (workspace_id IS NULL);

-- 14f. Admin audit: platform admins only, and only as themselves.
--      (cp_owner: cp.admin_set_workspace_plan writes here.)
ALTER TABLE cp.admin_audit_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.admin_audit_logs FORCE ROW LEVEL SECURITY;
CREATE POLICY admin_audit_read ON cp.admin_audit_logs FOR SELECT TO cp_app
  USING ((SELECT cp.is_platform_admin()));
CREATE POLICY admin_audit_write ON cp.admin_audit_logs FOR INSERT TO cp_app, cp_owner
  WITH CHECK ((SELECT cp.is_platform_admin()) AND admin_user_id = (SELECT cp.current_user_id()));


-- -----------------------------------------------------------------------------
-- 15. Grants (least privilege; RLS narrows rows further)
-- -----------------------------------------------------------------------------
-- cp_app: full CRUD on ordinary tenant tables
GRANT SELECT, INSERT, UPDATE, DELETE ON
  cp.candidate_profiles, cp.candidate_skills, cp.candidate_experiences, cp.candidate_projects,
  cp.candidate_education, cp.candidate_certifications, cp.approved_answers, cp.search_profiles,
  cp.application_answers, cp.idempotency_keys, cp.job_imports, cp.interview_briefs
  TO cp_app;
GRANT SELECT ON cp.subscriptions TO cp_app;   -- written only by cp.apply_billing_event
GRANT SELECT, INSERT, UPDATE ON
  cp.automation_policies, cp.usage_counters, cp.daily_reports,
  cp.notification_logs, cp.resume_parses, cp.resume_variants, cp.variant_claims,
  cp.cover_letters, cp.job_matches
  TO cp_app;
GRANT SELECT, INSERT ON cp.match_feedback, cp.ats_analyses, cp.ai_task_runs TO cp_app;

-- Append-only records
GRANT SELECT, INSERT ON
  cp.application_events, cp.consents, cp.audit_logs, cp.admin_audit_logs, cp.candidate_profile_versions
  TO cp_app;

-- Original resumes: content columns can never change after upload
GRANT SELECT, INSERT, DELETE ON cp.resume_documents TO cp_app;
GRANT UPDATE (scan_status, parser_status, is_primary) ON cp.resume_documents TO cp_app;

-- Applications and attempts: never deleted by the app; identity columns fixed
GRANT SELECT, INSERT ON cp.applications TO cp_app;
GRANT UPDATE (status, submission_channel, submission_evidence, outcome_stage, action_required,
              match_id, resume_variant_id, cover_letter_id, apply_link_opened_at, submitted_at)
  ON cp.applications TO cp_app;
GRANT SELECT, INSERT ON cp.application_attempts TO cp_app;
GRANT UPDATE (status, http_status, external_application_id, response_excerpt, finished_at)
  ON cp.application_attempts TO cp_app;
GRANT SELECT ON cp.application_overview, cp.recommended_jobs TO cp_app;

-- Identity and workspace
GRANT SELECT ON cp.users, cp.workspace_members TO cp_app;
GRANT SELECT ON cp.workspaces TO cp_app;
GRANT UPDATE (name, timezone) ON cp.workspaces TO cp_app;   -- plan_code: see section 12

-- Registry (writes pass only for platform admins, by policy)
GRANT SELECT, INSERT, UPDATE, DELETE ON
  cp.plans, cp.plan_entitlements, cp.job_sources, cp.companies, cp.company_boards, cp.employer_integrations
  TO cp_app;
GRANT SELECT ON cp.job_ingestion_runs TO cp_app;

-- Jobs (private imports only, by policy)
GRANT SELECT, INSERT, UPDATE, DELETE ON cp.jobs TO cp_app;

-- Operations
GRANT SELECT, INSERT ON cp.task_queue TO cp_app;
GRANT SELECT, INSERT, UPDATE ON cp.shedlock, cp.inbound_webhooks TO cp_app;

-- cp_system: shared catalogue only
GRANT SELECT ON cp.job_sources, cp.company_boards TO cp_system;
GRANT UPDATE (last_fetched_at, last_job_count, last_eligible_count, last_error, updated_at)
  ON cp.company_boards TO cp_system;
GRANT SELECT, INSERT, UPDATE ON cp.companies, cp.jobs, cp.job_ingestion_runs TO cp_system;
GRANT SELECT, INSERT ON cp.ai_task_runs TO cp_system;
GRANT INSERT ON cp.task_queue TO cp_system;
-- ON CONFLICT (queue, dedupe_key) needs SELECT on its columns. Nothing else is
-- readable: not the workspace, not the payload.
GRANT SELECT (queue, dedupe_key, status) ON cp.task_queue TO cp_system;
GRANT SELECT, INSERT, UPDATE ON cp.shedlock TO cp_system;

-- Functions
GRANT EXECUTE ON FUNCTION
  cp.is_platform_admin(),
  cp.bootstrap_identity(text, text),
  cp.lookup_identity(text),
  cp.mark_user_deleted(text),
  cp.purge_workspace(uuid),
  cp.suspend_integration(uuid, text),
  cp.prune_operations(interval),
  cp.apply_billing_event(text, timestamptz, text, text, text, text, timestamptz),
  cp.admin_set_workspace_plan(uuid, text, text),
  cp.workspace_entitlement(text),
  cp.reserve_api_submission(date),
  cp.settle_api_submission(date, text),
  cp.try_increment_usage(date, text),
  cp.application_transition_allowed(text, text, text),
  cp.submission_blockers(uuid)
  TO cp_app;
GRANT EXECUTE ON FUNCTION
  cp.list_active_workspaces(),
  cp.suggest_company_board(text, text, text),
  cp.claim_tasks(text, text, integer, interval),
  cp.complete_task(bigint, text),
  cp.fail_task(bigint, text, text, interval),
  cp.defer_task(bigint, text, timestamptz)
  TO cp_app, cp_system;


-- -----------------------------------------------------------------------------
-- 16. Seed data
-- -----------------------------------------------------------------------------
-- DRAFT values: product hypotheses to be priced after cost measurement (v1.0 §15.2).
INSERT INTO cp.plans (code, name) VALUES
  ('FREE', 'Free'), ('PRO', 'Pro'), ('PREMIUM', 'Premium');

INSERT INTO cp.plan_entitlements (plan_code, entitlement, value) VALUES
  ('FREE', 'SEARCH_PROFILES_MAX', 1),     ('PRO', 'SEARCH_PROFILES_MAX', 3),     ('PREMIUM', 'SEARCH_PROFILES_MAX', 5),
  ('FREE', 'KITS_PER_DAY', 5),            ('PRO', 'KITS_PER_DAY', 50),           ('PREMIUM', 'KITS_PER_DAY', 50),
  ('FREE', 'VARIANTS_PER_DAY', 5),        ('PRO', 'VARIANTS_PER_DAY', 50),       ('PREMIUM', 'VARIANTS_PER_DAY', 50),
  ('FREE', 'IMPORTS_PER_DAY', 10),        ('PRO', 'IMPORTS_PER_DAY', 50),        ('PREMIUM', 'IMPORTS_PER_DAY', 100),
  ('FREE', 'API_SUBMISSIONS_PER_DAY', 5), ('PRO', 'API_SUBMISSIONS_PER_DAY', 50), ('PREMIUM', 'API_SUBMISSIONS_PER_DAY', 50),
  ('FREE', 'ATS_ANALYSIS_LEVEL', 1),      ('PRO', 'ATS_ANALYSIS_LEVEL', 2),      ('PREMIUM', 'ATS_ANALYSIS_LEVEL', 2),
  ('FREE', 'MATCHING_LEVEL', 1),          ('PRO', 'MATCHING_LEVEL', 2),          ('PREMIUM', 'MATCHING_LEVEL', 2),
  ('FREE', 'ANALYTICS_LEVEL', 1),         ('PRO', 'ANALYTICS_LEVEL', 2),         ('PREMIUM', 'ANALYTICS_LEVEL', 2),
  ('FREE', 'TASK_PRIORITY', 0),           ('PRO', 'TASK_PRIORITY', 0),           ('PREMIUM', 'TASK_PRIORITY', 10);

-- terms_reviewed_at is NULL everywhere: each source's current API and terms must
-- be reviewed (and the date recorded) before production discovery is enabled.
INSERT INTO cp.job_sources (code, name, discovery_permission, submission_mode, terms_url, is_active, terms_review_notes) VALUES
  ('GREENHOUSE',      'Greenhouse Job Board API',            'PUBLIC_DISCOVERY', 'AUTHORIZED_API_PER_EMPLOYER', 'https://docs.greenhouse.io/job-board', true,  'VERIFY before production'),
  ('LEVER',           'Lever Postings API',                  'PUBLIC_DISCOVERY', 'AUTHORIZED_API_PER_EMPLOYER', 'https://github.com/lever/postings-api', true, 'VERIFY before production'),
  ('ASHBY',           'Ashby public job posting API',        'PUBLIC_DISCOVERY', 'LINK_ONLY',                   NULL, true,  'VERIFY endpoint and terms'),
  ('SMARTRECRUITERS', 'SmartRecruiters Posting API',         'PUBLIC_DISCOVERY', 'LINK_ONLY',                   NULL, true,  'VERIFY endpoint and terms'),
  ('ADZUNA',          'Adzuna (licensed-feed candidate)',    'REVIEW_REQUIRED',  'LINK_ONLY',                   NULL, false, 'Terms/licence review required'),
  ('JOOBLE',          'Jooble (licensed-feed candidate)',    'REVIEW_REQUIRED',  'LINK_ONLY',                   NULL, false, 'Terms/licence review required'),
  ('MANUAL',          'User-provided job (URL or pasted text)', 'USER_PROVIDED', 'LINK_ONLY',                   NULL, true,  NULL),
  ('LINKEDIN',        'LinkedIn (never fetched)',            'RESTRICTED',       'NOT_PERMITTED',               NULL, false, 'User pastes text; no automated access'),
  ('INDEED',          'Indeed (never fetched)',              'RESTRICTED',       'NOT_PERMITTED',               NULL, false, 'User pastes text; no automated access'),
  ('NAUKRI',          'Naukri (never fetched)',              'RESTRICTED',       'NOT_PERMITTED',               NULL, false, 'User pastes text; no automated access');

RESET ROLE;
