-- Schema v1.1, revision 3: section 10 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
