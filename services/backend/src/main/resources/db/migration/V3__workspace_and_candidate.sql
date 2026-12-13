-- Schema v1.1, revision 3: sections 6 to 7 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
