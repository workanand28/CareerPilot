-- Schema v1.1, revision 3: sections 11 to 16 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
