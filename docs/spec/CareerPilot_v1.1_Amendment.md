# CareerPilot AI: v1.1 amendment

| | |
|---|---|
| Amends | v1.0 blueprint, 12 December 2026 (confidential, not in this repository) |
| Companion | [v1.1 reference schema, revision 3](sql/v1.1_reference_schema.sql) |
| Date | 12 December 2026 |
| Status | Draft. Section 14 lists the decisions the product owner still has to make |

**How to read this set.** v1.0 stays the baseline for everything this document does not mention. Where they differ, this document wins. For tables, columns, constraints and database functions, the schema wins over both.

**Where this text comes from.** Revision 1 of the schema pointed to an amendment that could not be found. This document was rebuilt from v1.0 and the schema. These labels show how firm each statement is:

- No label: stated in v1.0 or already built into revision 1 of the schema.
- **[R2]**: added in schema revision 2 to close a gap against v1.0. Tested, but new.
- **[R3]**: added in schema revision 3, for job recommendations. The database rules are tested; the API and worker steps still have to be built.
- **[Proposed]**: a name or rule suggested here that nothing enforces yet.

## 1. What v1.1 changes

| Area | v1.0 | v1.1 |
|---|---|---|
| Queue, cache, outbox | RabbitMQ, Redis and `outbox_events` | One PostgreSQL table, `cp.task_queue`, plus ShedLock. A task is enqueued in the same transaction as the data it concerns, so no outbox is needed |
| Main way to apply | Automatic submission | The candidate applies on the employer's page using a prepared kit. API submission runs only where the employer has authorized it |
| Browser automation | Playwright for permitted workflows | Not in the MVP. No submission channel exists for it |
| Application status | One list of 16 values | Three separate fields: status, channel, outcome (section 6) |
| Source permission | One `permission_status` | Discovery permission and submission mode, stored separately |
| Employer API keys | `integration_credentials`, one per workspace | `employer_integrations`, one per company board. The key belongs to the employer, not the candidate |
| Finding jobs | User-started discovery runs | A shared catalogue filled from a curated list of company boards, plus private imports by each user |
| First recommendations | The candidate sets preferences, then starts a matching run | Confirming the resume starts them (section 9.1) **[R3]** |
| Preferences | `candidate_preferences` | `search_profiles`. These are also what v1.0 pricing calls "resume profiles" and "multiple career profiles" |
| Plan field | Both `plan_id` and `plan_code` | `plan_code` everywhere |
| Vector search | pgvector from the first migration | Deferred until an embedding model is chosen (section 14) |

## 2. Architecture

The modular monolith of v1.0 §4.2 is unchanged. These runtime parts replace v1.0 §4.5:

| Part | Database role | Work |
|---|---|---|
| Spring Boot API | `cp_app` | Requests, webhooks, admin actions |
| Tenant workers | `cp_app` | Tasks on `tenant.*` queues |
| Discovery worker | `cp_system` | Tasks on `system.*` queues. Cannot read candidate data |
| Scheduler | Either, under ShedLock | Enqueues due work and does nothing else |
| Migrations | `cp_owner`, through `SET ROLE` | Owns every object. Never used by a running service |

Spring Boot is the only way to the data. The `cp` schema is not exposed through the Supabase Data API, so the Supabase and Clerk third-party sign-in listed in v1.0 Appendix B is not needed.

Versions: PostgreSQL 17 and Java 21. Spring Boot 4.2.0 needs Java 17 to 27 and Maven 3.6.3 or later.

## 3. Tenant isolation

Every transaction that touches tenant data starts with:

```sql
SELECT set_config('app.workspace_id', :workspaceId, true),
       set_config('app.user_id',      :userId,      true);
```

- `true` limits the setting to the transaction, so a pooled connection cannot carry it into the next request.
- Without a context, tenant tables return no rows.
- Workers set the workspace and leave the user empty. Application events are then recorded as `SYSTEM`.
- The workspace comes from the verified Clerk token through `cp.lookup_identity`, never from the request body.

**The API must also check status.** `lookup_identity` returns the user's status but not the workspace's. Reject the request unless the user and `workspaces.status` are both `ACTIVE`. The API remembers an active user for 30 seconds, so a suspended or deleted account can work for at most that long.

**The email comes from Clerk.** `cp.bootstrap_identity` needs an email, but a Clerk session token has none by default. For a user it does not know yet, the API asks Clerk's Backend API (`GET /v1/users/{id}`, with the secret key) and takes the primary address, only if Clerk marks it verified. Requests that arrive together for the same new user share one answer. If Clerk does not answer or asks us to wait, the API answers 503 and creates nothing. A known user is not looked up again. If a setting in Clerk adds the address to the token as the claim `email`, the API uses the claim instead, and calls `cp.bootstrap_identity` again when it changes, to save the new address.

## 4. Job sources

### 4.1 Permission

v1.0 §5.8 maps to two fields on `job_sources`:

| v1.0 status | v1.1 |
|---|---|
| `PUBLIC_DISCOVERY` | `discovery_permission = PUBLIC_DISCOVERY` |
| `APPLICATION_LINK_ONLY`, `HUMAN_ASSISTED` | `submission_mode = LINK_ONLY` |
| `AUTHORIZED_API_SUBMISSION` | `submission_mode = AUTHORIZED_API_PER_EMPLOYER`, plus an `ACTIVE` row in `employer_integrations` |
| `RESTRICTED` | `discovery_permission = RESTRICTED` and `submission_mode = NOT_PERMITTED` |
| `REVIEW_REQUIRED` | `discovery_permission = REVIEW_REQUIRED` |
| (new) | `LICENSED_FEED` and `USER_PROVIDED` |

In production the discovery worker fetches from a source only when all of these hold: `is_active` is true, `terms_reviewed_at` is set, and `discovery_permission` is `PUBLIC_DISCOVERY` or `LICENSED_FEED`. The worker enforces this, not the database. No seeded source has a review date yet.

LinkedIn, Indeed and Naukri are never fetched. A user may paste the text of a listing. `jobs.origin_url` records where they saw it, and nothing opens that address.

### 4.2 Provider documentation, checked on 12 December 2026

| Provider | Confirmed | Still open |
|---|---|---|
| [Greenhouse](https://docs.greenhouse.io/job-board) | Only the application POST needs authentication (HTTP Basic), and it must go through our server. Every endpoint covers one board | No idempotency key, duplicate handling or rate-limit number is documented |
| [Lever](https://github.com/lever/postings-api) | HTTP 429 is returned above 2 application POSTs per second, and the limit may change without notice. A Super Admin of the employer's account creates the key. Candidates are merged by email address. Custom questions are not exposed. The EU has its own host | Idempotency is not documented |
| [Ashby](https://developers.ashbyhq.com/docs/public-job-posting-api) | One request returns a whole board. `includeCompensation=true` adds salary data | Authentication, rate limits and terms are not stated |
| [SmartRecruiters](https://developers.smartrecruiters.com/docs/posting-api) | Postings are listed per company with `limit` and `offset` | The page describes API key and OAuth access but does not say whether public postings need either |
| [LinkedIn](https://learn.microsoft.com/en-us/linkedin/talent/job-postings/api/overview?view=li-lts-2026-04) | Not accepting new partners for the Job Posting API | None |
| [Indeed](https://in.indeed.com/legal?hl=en) | Automating Indeed Apply outside its official tooling is prohibited | Only part of the terms was read |

Two consequences for connectors:

- Because neither Greenhouse nor Lever documents an idempotency key, a timeout can never be retried blindly. Section 6.4 enforces this.
- `company_boards.api_region` selects the Lever host: `GLOBAL` or `EU`. **[R2]**

## 5. Data model

### 5.1 Where each v1.0 table went

| v1.0 table | v1.1 |
|---|---|
| `candidate_preferences` | `search_profiles`, including titles, job types and salary range **[R2]** |
| `resume_claims` | `variant_claims` |
| `resume_generation_logs` | `resume_variants` (prompt and model) and `ai_task_runs` (usage, cost, subject **[R2]**) |
| `job_skills` | `jobs.requirements`, indexed for skill filters **[R2]** |
| `job_embeddings` | Deferred |
| `match_explanations` | `job_matches.explanation` |
| `integration_credentials` | `employer_integrations` |
| `outbox_events` | `task_queue` |

New in v1.1: `plans`, `plan_entitlements`, `platform_admins`, `company_boards`, `candidate_certifications`, `candidate_profile_versions` **[R2]**, `consents`, `cover_letters`, `job_imports`, `match_feedback`, `interview_briefs`, `idempotency_keys`, `inbound_webhooks`, `shedlock`.

`job_matches` keeps only the latest match for a search profile and job. `profile_version` and `scoring_version` show what it was computed from. An ineligible match has no score.

### 5.2 Vocabularies

| Field | Values |
|---|---|
| `search_profiles.role_categories`, `jobs.role_category` | `JAVA_BACKEND`, `SPRING_BOOT`, `SOFTWARE_ENGINEERING` (v1.0 §8.5), `OTHER_TECHNICAL` **[Proposed]** |
| `search_profiles.remote_scopes`, `location_data.workMode` **[Proposed]** | `REMOTE_INDIA`, `REMOTE_COUNTRY`, `REMOTE_REGION`, `REMOTE_WORLDWIDE`, `HYBRID`, `OFFICE` (the six modes of v1.0 §2.3) |
| `automation_policies.allowed_experience_levels` | `FRESHER`, `ENTRY_LEVEL` |
| Experience level of a job **[Proposed]** | `FRESHER` when `experience_min_months` is 0; `ENTRY_LEVEL` when it is 1 to 24. When the listing does not say, show the job for review and never prepare it automatically |
| Match category, from the score | 90 and above `EXCELLENT`; 80 up to 90 `STRONG`; 70 up to 80 `GOOD`; 60 up to 70 `MODERATE`; below 60 `WEAK` |

Scores have two decimals, so each band includes its lower bound and excludes the next one: 89.50 is `STRONG`.

### 5.3 JSON shapes [Proposed]

`jobs.location_data`:

```json
{
  "workMode": "REMOTE_COUNTRY",
  "eligibleCountries": ["IN"],
  "eligibleRegions": [],
  "eligibilityBasis": "EXPLICIT",
  "employmentCountry": "IN",
  "cities": ["Bengaluru"],
  "timeZones": ["Asia/Kolkata"],
  "officeDaysPerWeek": 0,
  "relocationRequired": false,
  "workAuthorizationRequired": true,
  "visaSponsorship": "NOT_OFFERED"
}
```

`eligibilityBasis` is `EXPLICIT`, `CONFIRMED` or `UNKNOWN`. A remote listing that does not say who may apply is `UNKNOWN`, and the matcher must not treat it as open to India.

`jobs.requirements`:

```json
{
  "skills": [{"name": "java", "required": true}, {"name": "kafka", "required": false}],
  "degree": {"level": "BACHELOR", "disciplines": ["CS", "IT"], "required": true},
  "responsibilities": ["Build REST APIs"]
}
```

Skill names are stored in normalized form. Filter with `@>`, which uses the index: `requirements @> '{"skills":[{"name":"java","required":true}]}'`.

`candidate_profiles.work_authorization` holds all the eligibility answers of v1.0 §2.4:

```json
{
  "authorizedCountries": ["IN"],
  "needsSponsorship": true,
  "relocation": {"willing": true, "cities": ["Pune"]},
  "timeZones": ["Asia/Kolkata"],
  "confirmedAt": "2026-12-12T10:00:00Z"
}
```

Other shapes:

- `search_profiles.locations`: `[{"country": "IN", "city": "Bengaluru"}]`. Leave out `city` for the whole country.
- `job_matches.eligibility`: `{"eligible": true, "reasons": []}`, as in v1.0 §8.6.
- `job_matches.explanation`: `{"matchedSkills": [], "missingSkills": [], "evidence": []}`.
- `variant_claims.evidence_refs`: an array of `"<table>:<row id>"`, for example `"candidate_projects:6f1c…"`.

## 6. Applications

### 6.1 Three fields instead of one

| Field | Question it answers |
|---|---|
| `status` | Where is this application in our pipeline? |
| `submission_channel` | How does it reach the employer? |
| `outcome_stage` | What did the employer do afterwards? |

`submission_evidence` says how we know it was sent: `API_CONFIRMED` or `USER_REPORTED`.

### 6.2 The 16 statuses of v1.0

| v1.0 status | v1.1 |
|---|---|
| `DISCOVERED` | A row in `jobs` |
| `MATCHED` | A row in `job_matches` |
| `ELIGIBILITY_REJECTED` | `job_matches.status = INELIGIBLE` |
| `RESUME_GENERATION_PENDING` | `applications.status = PREPARING`, variant `GENERATING` |
| `RESUME_GENERATED` | Variant `READY` |
| `ATS_ANALYZED` | A row in `ats_analyses` |
| `READY_FOR_SUBMISSION` | `READY` |
| `AWAITING_USER_ACTION`, `SUBMISSION_QUEUED`, `SUBMITTED`, `SUBMISSION_UNKNOWN`, `FAILED` | Same names |
| `WITHDRAWN` | `CANCELLED` before submission; outcome `WITHDRAWN` after it |
| `INTERVIEW`, `REJECTED`, `OFFER_RECEIVED` | The outcome of the same name |

New values: statuses `DRAFT`, `PREPARING` and `CANCELLED`; outcomes `AWAITING_RESPONSE` and `SHORTLISTED`. `NO_RESPONSE` is calculated after 30 days of waiting and is never stored.

### 6.3 Allowed changes of status

| From | To |
|---|---|
| `DRAFT` | `PREPARING`, `CANCELLED` |
| `PREPARING` | `READY`, `AWAITING_USER_ACTION`, `FAILED`, `CANCELLED` |
| `READY` | `PREPARING`, `AWAITING_USER_ACTION`, `SUBMISSION_QUEUED`, `CANCELLED` |
| `AWAITING_USER_ACTION` | `PREPARING`, `READY`, `CANCELLED` |
| `SUBMISSION_QUEUED` | `SUBMISSION_UNKNOWN`, `FAILED`, `AWAITING_USER_ACTION`, `CANCELLED` |
| `SUBMISSION_UNKNOWN` | `FAILED` |
| `FAILED` | `PREPARING`, `READY`, `CANCELLED` |
| `SUBMITTED`, `CANCELLED` | None |

`SUBMITTED` with `API_CONFIRMED` is reachable only from `SUBMISSION_QUEUED` or `SUBMISSION_UNKNOWN`. `SUBMITTED` with `USER_REPORTED` is reachable from every status except `SUBMISSION_QUEUED` and `CANCELLED`, and an application may also be created that way.

One live application is allowed per workspace and job. Cancelling frees the job, which is the reapplication policy v1.0 §6.4 asked for.

### 6.4 Protection against double submission [R2]

- An application cannot leave `SUBMISSION_QUEUED` or `SUBMISSION_UNKNOWN` for anything except `SUBMITTED` until every attempt is known to have failed. In revision 1, a user could cancel while a request was in flight and then apply again.
- `API_CONFIRMED` needs an attempt that is `SUCCEEDED` or `RECONCILED_SUCCESS`.

### 6.5 Submission gates [R2]

`cp.submission_blockers(application_id)` returns the gates of v1.0 §9.2 that are not met. The API shows the list as the preflight result. The database checks it twice: when the application is queued, and again when the attempt is recorded just before the external call. Consent or permission withdrawn in between therefore stops the submission.

| Blocker | Passes when |
|---|---|
| `CHANNEL_NOT_API` | The channel is `AUTHORIZED_API` |
| `JOB_CLOSED` | The job is active and has not expired |
| `SOURCE_NOT_AUTHORIZED` | The source allows it, and the employer's integration is `ACTIVE`, unexpired and scoped to submit |
| `NOT_ELIGIBLE` | The linked match is `ELIGIBLE` or `SAVED` |
| `RESUME_NOT_VERIFIED` | The linked resume variant is `READY` and was made for this job |
| `ANSWERS_NEED_REVIEW` | Required answers are filled in, and each answer has an acceptable source (see below) |
| `CONSENT_MISSING` | The latest `API_SUBMISSION` consent is granted |
| `AUTOMATION_OFF` | API submission is enabled and automation is not paused |

The same function returns `APPLICATION_NOT_FOUND` for an unknown id. Recording an attempt can also fail with `WRONG_INTEGRATION`, when the key belongs to another employer's board.

Acceptable sources for an answer, from v1.0 §9.3:

| Category | Accepted without confirmation on this application |
|---|---|
| Contact, education, skills, experience | Profile facts, approved answers, answers the user typed |
| Work authorization, sponsorship, salary, notice period, relocation, other | Approved answers, answers the user typed |
| EEO, legal declaration | Nothing. The candidate confirms each one |

An AI suggestion always needs confirmation. The daily quota is not in this list because `cp.reserve_api_submission` checks and reserves it in one step.

### 6.6 Submission, step by step

1. Reserve a slot with `cp.reserve_api_submission(local date)`. If it returns false, defer the task.
2. Insert the attempt as `IN_FLIGHT`, with that date as `quota_date`, and commit.
3. Call the employer.
4. Record the result:

| Result | Attempt | Application | Slot |
|---|---|---|---|
| Definite success | `SUCCEEDED` | `SUBMITTED`, `API_CONFIRMED` | `CONFIRMED` |
| Answer rejected | `FAILED` | `AWAITING_USER_ACTION` | `RELEASED` |
| HTTP 429 | `FAILED` | Stays `SUBMISSION_QUEUED` | `RELEASED`; defer the task until `Retry-After` |
| HTTP 401 or 403 | `FAILED` | `FAILED` | `RELEASED`; call `cp.suspend_integration` **[R2]** and alert |
| Timeout, dropped connection or HTTP 5xx | `UNKNOWN` | `SUBMISSION_UNKNOWN` | Held until reconciled |

5. Reconcile unknown attempts before anything else happens to the application. Settle the slot on the attempt's own `quota_date`.

The key sent to the employer is `application_id:attempt_no`. It replaces the `workspace:job` key of v1.0 §9.5, which would have blocked a corrected resubmission. The `Idempotency-Key` header on our own API is generated by the client and kept in `idempotency_keys` for 24 hours.

## 7. Plans, quota and billing

### 7.1 Entitlements

These are draft values from v1.0 §15.2, to be priced after costs are measured.

| Entitlement | Free | Pro | Premium |
|---|---|---|---|
| `SEARCH_PROFILES_MAX` | 1 | 3 | 5 |
| `KITS_PER_DAY` | 5 | 50 | 50 |
| `VARIANTS_PER_DAY` | 5 | 50 | 50 |
| `IMPORTS_PER_DAY` | 10 | 50 | 100 |
| `API_SUBMISSIONS_PER_DAY` | 5 | 50 | 50 |
| `ATS_ANALYSIS_LEVEL`, `MATCHING_LEVEL`, `ANALYTICS_LEVEL` **[R2]** | 1 (basic) | 2 (advanced) | 2 (advanced) |
| `TASK_PRIORITY` **[R2]** | 0 | 0 | 10 |

The API submission limit is the lowest of the plan, the user's own setting and the platform ceiling of 50, counted per workspace and local calendar day. Only API submissions use it. `cp.try_increment_usage` checks only the plan limit, so the API must also apply the user's `daily_kit_limit`. For limits set by an employer or source, only `employer_integrations.rate_limit_per_minute` exists, and the worker applies it.

After a downgrade, existing search profiles stay. No new one can be added until the workspace is under its limit.

### 7.2 Changing a plan [R2]

`cp_app` can no longer write `workspaces.plan_code` or `subscriptions`. A plan changes in two ways:

- **Billing webhook.** Verify the signature, insert the event into `inbound_webhooks`, set the workspace context from metadata our server attached at checkout, then call `cp.apply_billing_event`. Repeated events return `DUPLICATE` and late ones return `STALE`. Each change is written to `audit_logs`.
- **Platform admin.** `cp.admin_set_workspace_plan` needs a reason and writes to `admin_audit_logs`. Use it for pilot users until billing exists.

`TRIALING`, `ACTIVE` and `PAST_DUE` keep the paid plan. `CANCELLED` and `EXPIRED` return the workspace to Free at once. If a customer cancels for the end of the period, keep sending `ACTIVE` until the period ends.

### 7.3 Automation settings

| v1.0 §8.9 setting | v1.1 column on `automation_policies` |
|---|---|
| `enabled` | `paused`, inverted |
| `dailyApplicationLimit` | `daily_api_submission_limit` |
| `minimumMatchScore` | `min_match_score_for_auto` |
| `allowedExperienceLevels` | `allowed_experience_levels` **[R2]** |
| `autoGenerateResumes` | `auto_prepare_kits`, limited by `daily_kit_limit` |
| `autoSubmitAuthorizedSources` | `api_submission_enabled` |
| `maxSalaryMismatchPercentage` | `max_salary_mismatch_percent` **[R2]** |
| `allowBrowserAutomation` | Removed |
| `requireApprovalForUnknownQuestions` | Removed as a setting. It is always on |

The score, experience and salary settings decide what automation picks up by itself. The worker applies them. They do not block an application the user starts.

## 8. Background work

| Queue | Trigger |
|---|---|
| `system.discovery` | Schedule, per active board |
| `system.parse_jobs` **[Proposed]** | New or changed shared jobs |
| `tenant.match` | Profile confirmed or changed; search profile created or changed; new jobs |
| `tenant.submit` | Application queued |
| `tenant.delete_workspace` | Account deletion |
| `tenant.parse_resume`, `tenant.resolve_import`, `tenant.prepare_kit`, `tenant.reconcile`, `tenant.daily_report`, `tenant.notify`, `tenant.export_data` **[Proposed]** | As named |

Rules for workers:

- `claim_tasks` gives a lease of five minutes by default. Finish or fail the task within it, because an expired lease is handed to another worker.
- `fail_task` with a delay retries while attempts remain. Without a delay it goes straight to `DEAD`. Alert on every `DEAD` task.
- `defer_task` is for rate limits and does not use up an attempt.
- Payloads and dedupe keys hold ids and versions only, never personal data.
- Set `priority` from the `TASK_PRIORITY` entitlement.

## 9. AI, matching and resumes

### 9.1 Recommended jobs from the confirmed profile [R3]

A candidate uploads a resume, confirms the profile read from it, and then sees recommended jobs. They do not have to fill in a search first. In revision 2 nothing created a search profile at that point, and a match cannot exist without one.

1. The confirm screen shows the extracted facts and the search we will run, for example "Java backend and Spring Boot jobs in Pune, or remote from India". The candidate can correct both. Country is required here, because eligibility cannot be checked without it.
2. `PUT /resumes/{id}/parsed-profile` does the following in one transaction, in this order:
   - Saves the facts, sets `confirmed_at`, raises `profile_version` and stores the snapshot. Writing the profile row first makes a double click wait, so it cannot create two searches.
   - Creates the first search profile, with `origin = PROFILE`, if the workspace has never had one.
   - Enqueues `tenant.match` for every active search profile. The dedupe key holds the search id, the profile version and the search's `updated_at`, so a change made during a run queues another run. The API must set `updated_at` on every edit, because the database does not.
3. The worker checks eligibility first and then scores, using confirmed facts only. Scoring uses rules and makes no AI call. **[Proposed]**
4. `GET /recommendations` reads the view `cp.recommended_jobs`, best score first. Each job shows its score and its matched and missing skills.

**The first search [Proposed]**

| Field | Taken from the confirmed profile |
|---|---|
| `name` | "Recommended for you" |
| `role_categories` | Titles, projects and skills. Java gives `JAVA_BACKEND`, Spring Boot gives `SPRING_BOOT`, other software work gives `SOFTWARE_ENGINEERING`. If nothing fits, `OTHER_TECHNICAL` |
| `locations` | Country and city, plus the cities the candidate would move to |
| `remote_scopes` | `REMOTE_INDIA` for India, otherwise `REMOTE_COUNTRY`; always `REMOTE_WORLDWIDE`, `HYBRID` and `OFFICE` |
| `base_resume_id` | The resume just confirmed |
| Titles, job types, salary | Left empty, which means any. Never guess a salary |
| `min_match_score` | 70, the default |

**What the list contains.** The view returns a job only when all of these hold:

- The profile is confirmed and the search is not archived.
- The candidate is eligible and the score reaches `min_match_score`.
- The job is open, is not a duplicate and has no fraud signal. A flagged job can still be found in the catalogue, where the page must show a warning.
- The candidate has not dismissed the job in any search, and has no live application for it.

A job found by two searches appears once, with its better score. `is_outdated` is true when the profile changed after the job was scored, and the page then shows "Updating".

**Keeping it current**

- When the profile changes, the API rebuilds the `PROFILE` search from it. Once the candidate edits that search, on the confirm screen or later, the API sets `origin` to `USER` and never overwrites it.
- Scoring again keeps `DISMISSED` and `SAVED`. The exception is a job that becomes ineligible, which leaves the list.

**What the page shows [Proposed].** The response is `{"status": "PREPARING", "jobs": []}` while the list is empty and a `tenant.match` task is waiting or running. After that, `status` is `READY`, or `NO_MATCHES` when nothing qualifies. For `NO_MATCHES`, offer to widen the location, lower the score or import a job. Never fill the page with weak matches without saying so.

### 9.2 Other additions

v1.0 §7 stands, with these additions:

- A resume file can be parsed only after its malware scan is `CLEAN`. **[R2]**
- A variant becomes `READY` only when both files exist and it has at least one claim, all `SUPPORTED`. After that its content and claims are fixed. To change one, move it back to `GENERATING` or create another. **[R2]**
- Employment months count jobs only, never personal projects.
- Every profile change raises `profile_version` and stores a snapshot in `candidate_profile_versions`. The API writes both in one transaction. **[R2]**
- Matching starts without vector similarity. Skill and text search cover the MVP (section 14).

## 10. API changes

Conventions stay as in v1.0 §8.1 and §8.10. Paths below are **[Proposed]**, except where they change a v1.0 path.

| v1.0 endpoint | Change |
|---|---|
| `POST /discovery-runs` | Admin only, as `POST /admin/boards/{id}/fetch`. It enqueues `system.discovery` with the admin's own workspace id. The database does not check for admin rights here, so the API must. Users search the shared catalogue |
| `GET /discovery-runs`, `GET /discovery-runs/{id}` | Admin only |
| `PUT /candidate/preferences` | Replaced by `/search-profiles` |
| `PUT /resumes/{id}/parsed-profile` | Also creates the first search and starts matching (section 9.1) **[R3]** |
| `POST /applications/prepare` | Returns `READY` instead of `READY_FOR_SUBMISSION`, and `preflight` becomes `{"ready": false, "blockers": ["CONSENT_MISSING"]}` |
| `POST /applications/{id}/feedback` | Sets `outcome_stage` |

v1.0 describes these features but gives them no endpoint:

| Endpoint | Purpose |
|---|---|
| `GET, POST /search-profiles`; `PUT, DELETE /search-profiles/{id}` | Search profiles. `DELETE` archives |
| `GET /recommendations` | Recommended jobs (section 9.1) **[R3]** |
| `PUT /matches/{id}/status` | Save, dismiss or restore a job |
| `GET, POST /candidate/experiences`, `/education`, `/certifications`; `PUT, DELETE` on `/{id}` | The other profile sections |
| `GET /candidate/profile/versions` | Version history |
| `GET, PUT /approved-answers` | Reusable answers |
| `POST /job-imports`, `GET /job-imports/{id}` | Import by ATS link or pasted text |
| `GET, PUT /applications/{id}/answers` | Review and confirm answers. The API must refuse edits once the application is queued, because the database does not |
| `POST /applications/{id}/apply-link-opened` | Records that the user went to the employer's page |
| `POST /applications/{id}/report-submission` | The user says they applied |
| `GET, POST /consents` | Grant or withdraw. Each change is a new row |
| `POST /account/export`, `DELETE /account` | Section 11 |
| `POST /webhooks/clerk`, `/webhooks/resend`, `/webhooks/billing` | Signed and deduplicated by event id |
| `/admin/boards`, `/admin/integrations`, `/admin/sources`, `/admin/workspaces/{id}/plan` | Platform admins only |

## 11. Privacy and retention

### 11.1 Account deletion [R2]

Revision 1 could mark a workspace for deletion, but no running service could delete it.

1. `DELETE /account` deletes the Clerk user. Clerk then sends `user.deleted`.
2. In one transaction, the webhook handler records the event and calls `cp.mark_user_deleted`. For each workspace returned, it sets the context and enqueues `tenant.delete_workspace`.
3. The worker deletes the stored files named in `resume_documents`, `resume_variants` and `cover_letters`. If any deletion fails, it retries and stops here.
4. The worker calls `cp.purge_workspace`, which removes every tenant row and erases the user's email. The running task's own row goes too, so `complete_task` returns false. Treat that as success.

The `users` row stays with its Clerk id and a placeholder email, so that a late request cannot recreate the account.

Deleting only the candidate profile is refused once applications exist. In revision 1 it silently erased the application history.

### 11.2 Export

`POST /account/export` enqueues `tenant.export_data`. The worker reads every tenant table in the workspace context, writes one archive to private storage and sends a short-lived link. **[Proposed]**

### 11.3 Retention

| Data | Kept for | Enforced by |
|---|---|---|
| Finished tasks, processed webhooks | 30 days, never under 7 | `cp.prune_operations`, run daily **[R2]** |
| Idempotency keys | 24 hours | A per-workspace clean-up using `expires_at` |
| Profile, resumes, variants, applications | Until the account is deleted | `cp.purge_workspace` |
| `ai_task_runs`, `audit_logs`, `consents` | Until the account is deleted | `cp.purge_workspace` |
| `admin_audit_logs` | Not decided | Section 14 |
| Backups, application logs | Not decided | Section 14 |

### 11.4 Legal dates not verified

The DPDP commencement dates in v1.0 §14.3 could not be re-checked. The MeitY, PIB and Gazette sites refused automated access on 12 December 2026. Counsel should confirm the dates, and also whether any rule requires personal data or logs to be kept for a minimum time after deletion. `cp.purge_workspace` removes everything at once, so that answer is needed before launch.

## 12. What changed in the schema

### 12.1 Revision 2: gaps against v1.0

| # | Gap in revision 1 | Change |
|---|---|---|
| 1 | No service could delete a workspace | `purge_workspace` |
| 2 | A late request could restore a deleted user's email | `bootstrap_identity` leaves it erased |
| 3 | Deleting a profile erased application history | The foreign key no longer cascades |
| 4 | The app role could change the plan of the workspace in context | `apply_billing_event`, `admin_set_workspace_plan`; fixed list of subscription statuses; direct writes revoked |
| 5 | Queueing did not check consent, permission, answers or the resume | `submission_blockers` and two triggers |
| 6 | Employer authorization could not expire | `employer_integrations.expires_at` |
| 7 | The worker could not pause a failing integration | `suspend_integration` |
| 8 | Cancelling during a request allowed a second submission, and `API_CONFIRMED` needed no attempt | Both are checked against `application_attempts` |
| 9 | A resume could be `READY` with unsupported claims | Claim triggers |
| 10 | An infected file could be parsed | Check on `resume_documents` |
| 11 | The discovery role could not enqueue without duplicates | Read access to three columns of `task_queue` |
| 12 | Nobody could remove old tasks or webhooks | `prune_operations` |
| 13 | v1.0 fields with nowhere to go | Phone, contact email, profile versions, job salary, duplicate link and count, search titles, job types and salary, experience levels, salary mismatch, AI run subject, feature-level entitlements, Lever EU region |
| 14 | No index for location or skill filters | Two GIN indexes on `jobs` |

### 12.2 Revision 3: recommendations from the confirmed profile

| # | Gap in revision 2 | Change |
|---|---|---|
| 1 | A search made from the profile looked the same as one the candidate wrote | `search_profiles.origin`, and at most one `PROFILE` search per workspace |
| 2 | No single rule for which jobs to recommend | `cp.recommended_jobs`, a view that respects tenant isolation |

## 13. Plan and measurement

### 13.1 Roadmap changes to v1.0 §12

| Week | Change |
|---|---|
| 1 | Add the task queue and ShedLock. v1.0 planned RabbitMQ for week 8, but resume parsing needs a queue in week 2 |
| 3 | Add company boards and private imports |
| 4 | No vector similarity. Add to the checkpoint: a candidate who confirms a resume sees recommended jobs without filling in a search. This needs the jobs from week 3 |
| 7 | Self-submit kits come first. API submission sits behind the gates of section 6.5 |
| 8 | No RabbitMQ or Playwright. The checkpoint is a controlled test submission, which needs an employer's written test procedure. Without one, the checkpoint is a self-reported submission |
| 9 | Include deletion, export and pruning |

### 13.2 Measuring results

Report `API_CONFIRMED` and `USER_REPORTED` submissions separately, and never add them together under the word "confirmed".

| Daily report line (v1.0 §10.1) | Source |
|---|---|
| Jobs discovered | `job_ingestion_runs.inserted_count` |
| Duplicate listings removed | `job_ingestion_runs.duplicate_count` **[R2]** |
| Eligible matches | `job_matches` that are not `INELIGIBLE`, by `created_at` |
| Resume variants generated, applications prepared | `usage_counters.variants_generated`, `kits_prepared` |
| Confirmed submissions | `usage_counters.api_submissions_confirmed` |
| Submissions you reported | `usage_counters.self_submissions_reported` |
| Awaiting your action, failed, unresolved | `applications.status` |

**Shortlisting rate** counts applications that ever reached `SHORTLISTED`, `INTERVIEW` or `OFFER_RECEIVED`, read from `application_events`. **Interview conversion** counts those that ever reached `INTERVIEW` or `OFFER_RECEIVED`. The table in v1.0 §17.2 is a snapshot of current stages. Using a snapshot for the rate would lower it each time someone moved from shortlist to interview.

## 14. Decisions needed from the product owner

| # | Decision | Recommendation |
|---|---|---|
| 1 | Ashby and SmartRecruiters are seeded as active, but v1.0 §5.6 calls them candidates for investigation | Set both to `REVIEW_REQUIRED` and inactive until someone has read their terms |
| 2 | Embedding model, and whether the MVP needs vector similarity | Launch without it. Add a `job_embeddings` migration once a model fixes the dimension |
| 3 | What "basic" and "advanced" mean for ATS analysis, matching and analytics | Define before pricing. The entitlement values exist but nothing uses them |
| 4 | v1.0 limits "daily job discovery" by plan, but the catalogue is now shared | Drop the limit, or limit how many new matches a Free user sees each day |
| 5 | Whether `PAST_DUE` keeps the paid plan, and for how long | Keep it during the provider's retry period |
| 6 | Retention for backups, logs and admin audit records, and proof of consent after deletion | Ask counsel together with section 11.4 |
| 7 | AI provider and models | Choose before week 2, and review retention and training terms first |
| 8 | Billing provider | Not needed until plans are sold. Pilot plans use the admin function |
| 9 | Daily limits set by an employer or source (v1.0 §9.4) are not stored | Add a daily limit to `employer_integrations` if the first employer agreement contains one |

## Appendix A. Database errors and API responses

The HTTP mapping is **[Proposed]**.

| SQLSTATE | Meaning | HTTP | API code |
|---|---|---|---|
| `CPQ01` | Search-profile limit reached | 409 | `PLAN_LIMIT_REACHED` |
| `CPQ02` | Settling a slot that was not reserved | 500 | Worker bug: alert |
| `CPS01` | Status change not allowed | 409 | `ILLEGAL_STATUS_CHANGE` |
| `CPS02` | Resume variant not verified, or already final | 409 | `RESUME_NOT_VERIFIED` |
| `CPS03` | A submission gate failed | 422 | `SUBMISSION_BLOCKED`, with the blockers |
| `CPS04` | A submission attempt is unresolved | 409 | `SUBMISSION_UNRESOLVED` |
| `23505` on `applications_one_active_per_job` | Already applied to this job | 409 | `DUPLICATE_APPLICATION` |
| `23503` when deleting a profile | The profile has applications | 409 | `PROFILE_HAS_APPLICATIONS` |
| `55000` | Purging a workspace that is not being deleted | 500 | Worker bug: alert |
| `42501` | Wrong or missing workspace context, or no permission | 403 | `FORBIDDEN` |
| `22023` | Invalid argument | 400 | `INVALID_REQUEST` |

## Appendix B. Corrections to v1.0

| v1.0 | Correction |
|---|---|
| §5.4 "a limit of more than two application POSTs per second" | The limit is 2 per second. Lever answers 429 above that |
| §6.5 `plan_id`, §6.6 `plan_code` | `plan_code` |
| §6.5 `integration_credentials` keyed by workspace | Contradicts §5.3 and §5.4, where the key is the employer's |
| §7.3 score bands 80-89 and 90-100 | Leave 89.5 undefined. See section 5.2 |
| §9.4 ceiling "per workspace/user" | Per workspace |
| §14.1 audience validation of the Clerk token | A Clerk session token has no audience. The API checks the authorized party (`azp`), which is the website the token was made for |
| §12 RabbitMQ in week 8 | A queue is needed in week 2 |
| §16.4 steps numbered 12 to 19 | They are steps 1 to 8 |

## Appendix C. Test harness

[sql/schema-check](sql/schema-check) applies the schema to an embedded PostgreSQL 17 and tests it through the real `cp_app` and `cp_system` roles. It needs JDK 21 or later and Maven, but no Docker or local PostgreSQL.

```
cd docs/spec/sql/schema-check
mvn -q exec:exec
```

Expected last line: `passed=171 failed=0`. The exit code is 1 if any check fails.

| Area | Examples |
|---|---|
| Isolation | No context means no rows; one tenant cannot read, change or reference another's data |
| Concurrency | 8 simultaneous first requests create one workspace; 80 reservations against a limit of 50 grant exactly 50; cancelling during an attempt is refused |
| Recommendations | 6 simultaneous confirmations create one search; closed, duplicate, flagged, dismissed and applied jobs stay out; scoring again keeps the candidate's choices |
| Submission | Every gate except the channel check is seen to block; withdrawn consent stops a queued application |
| Billing | Repeated, late and unrecorded events; no direct plan changes |
| Deletion | After a purge, no table holds a row of the workspace |

Not covered: the API, file storage, real provider calls, `pgvector`, and Supabase's own roles. Run the harness against a Supabase project before the first deployment.
