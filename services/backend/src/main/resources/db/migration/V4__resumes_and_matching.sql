-- Schema v1.1, revision 3: sections 8 to 9 of docs/spec/sql/v1.1_reference_schema.sql.
-- Never edit this file after it has run. Add a new migration, and update the schema file too.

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
