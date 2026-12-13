-- Schema v1.1, revision 3: sections 4 to 5 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
