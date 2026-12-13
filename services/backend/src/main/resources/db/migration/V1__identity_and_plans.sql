-- Schema v1.1, revision 3: sections 1 to 3 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
