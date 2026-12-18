# CareerPilot AI: day-by-day plan

10 weeks, 70 days. Each week has six building days and one day to check and catch up.

**How to use this file**

- Work from top to bottom. Tick a box (`[x]`) when the task is finished and tested.
- One day means about six focused hours. If you work part-time, treat each day as a step, not a date.
- Do not start a new week until the check on its last day passes.
- The design is in the [amendment](docs/spec/CareerPilot_v1.1_Amendment.md) ("A" below) and the v1.0 blueprint ("B" below), which is confidential and not in Git. Where they differ, the amendment wins. For tables and columns, the [schema](docs/spec/sql/v1.1_reference_schema.sql) wins.

## Progress

| Week | Days | Goal | Check that must pass | Done |
|---|---|---|---|---|
| 1 | 1–7 | Foundation | Two test accounts cannot see each other's data | [x] |
| 2 | 8–14 | Profile and resume | Upload a resume, correct it, confirm it | [ ] |
| 3 | 15–21 | Job discovery | Real jobs from two permitted sources | [ ] |
| 4 | 22–28 | Matching | Recommended jobs appear after confirming a resume | [ ] |
| 5 | 29–35 | Tailored resume | Download a resume with no unsupported claim | [ ] |
| 6 | 36–42 | ATS check | A readiness report with clear advice | [ ] |
| 7 | 43–49 | Applications | Prepare and track an application safely | [ ] |
| 8 | 50–56 | Submission and email | Test submission works, and email numbers match the database | [ ] |
| 9 | 57–63 | Plans, admin, privacy | Limits work, and an account can be exported and deleted | [ ] |
| 10 | 64–70 | Launch | All release checks pass and the pilot starts | [ ] |

## Decisions to make on time

| Before | Decide | Suggestion |
|---|---|---|
| Day 10 | Which malware scanner to use | ClamAV is free and runs on Windows |
| Day 12 | Which AI provider to use | Read its data retention and training terms first |
| Day 15 | Keep Ashby and SmartRecruiters on or off | Off until their terms are read (A 14) |
| Day 26 | What to do with jobs scoring 60–69 | Put them under a "Show more" button |
| Day 40 | What "basic" and "advanced" mean for each plan | Decide before setting prices (A 14) |
| Day 62 | How long to keep backups, logs and admin records | Ask the lawyer |

## Start these early, because other people are slow

- [ ] Week 3: read the Greenhouse and Lever terms
- [ ] Week 4: contact one or two employers about permission for API submission
- [ ] Week 5: contact a privacy lawyer about India's data protection (DPDP) rules (A 11.4)
- [ ] Week 7: buy the domain and verify it for email

---

## Week 1: Foundation

Read first: A 2 and A 3, B 4 and B 11.

### Day 1: Set up the project

- [x] **Prepare your computer**
  - [x] Install the current LTS version of Node.js (26.15.0, with `fnm`)
  - [x] Check that `java --version`, `mvn --version`, `node --version` and `git --version` all work
- [x] **Create accounts**
  - [x] GitHub, Supabase and Clerk, on their free plans
  - [x] Turn on two-step login for each one
- [x] **Create the repository**
  - [x] Run `git init -b main` in this folder
  - [x] Add a `.gitignore` for `.env*`, `target/`, `node_modules/` and `.next/`
  - [x] Create the folders `apps/web` and `services/backend`
  - [x] Write a short `README.md` that says how to run the project
- [x] **Upload it**
  - [x] Make the first commit
  - [x] Create the GitHub repository. It is public, so the confidential blueprint PDF stays out of Git
  - [x] Push

**Done when:** the code is on GitHub, and the repository holds no password, key or confidential file.

### Day 2: Start the backend

- [x] **Generate the Spring Boot project** at start.spring.io
  - [x] Choose Maven, Java 21 and the group `com.careerpilot`
  - [x] Add Web, Validation, Actuator, Security and OAuth2 Resource Server. Database parts come on Day 3
  - [x] Put it in `services/backend`
- [x] **Configure it**
  - [x] Create `application.yml`, `application-dev.yml` and `application-prod.yml`
  - [x] Read every secret from an environment variable
  - [x] Leave only `/actuator/health` open; everything else needs sign-in
- [x] **Set the error format**
  - [x] Return `timestamp`, `status`, `code`, `message`, `traceId` and `fieldErrors` (B 8.10)
  - [x] Never return a stack trace
- [x] **Write the first tests**
  - [x] The health address answers 200
  - [x] Any other address without a token answers 401

**Done when:** `/actuator/health` says `UP` and both tests pass.

### Day 3: Create the database

- [ ] **Create the Supabase project**
  - [x] Use PostgreSQL 17
  - [x] Use a region close to your users. The project is in Tokyo, and stays there (decided on 18 December 2026)
  - [ ] Check that `cp` is not in the list of exposed API schemas
- [ ] **Create the roles**
  - [x] Run PART 0 of the schema once, as `postgres`. The setup command in the README does this
  - [x] Set strong passwords for `cp_app` and `cp_system`, and store them outside Git. The same command makes them and saves them in `.env`
  - [ ] Copy them to your password manager
- [x] **Split PART 1 into six Flyway migrations**, keeping the statements in the same order
  - [x] `V1` sections 1–3, `V2` sections 4–5, `V3` sections 6–7
  - [x] `V4` sections 8–9, `V5` section 10, `V6` sections 11–16
  - [x] Leave out the last line, `RESET ROLE`
- [x] **Connect the backend**
  - [x] Add Spring Data JPA, Flyway and the PostgreSQL driver
  - [x] Flyway connects as `postgres` and first runs `SET ROLE cp_owner`
  - [x] The application itself connects as `cp_app`, never as `postgres`
- [x] **Run the schema tests**
  - [x] In `docs/spec/sql/schema-check`, run `mvn -q exec:exec`

**Done when:** the backend starts, the 48 tables exist, and the tests end with `passed=171 failed=0`.

### Day 4: Start the website

- [x] **Create the Next.js app** in `apps/web`
  - [x] Use TypeScript and Tailwind CSS
  - [x] Add shadcn/ui
- [x] **Add Clerk**
  - [x] Put the keys in `.env.local`
  - [x] Build the sign-up and sign-in pages
  - [x] Turn on email verification
- [x] **Build the first pages**
  - [x] A simple landing page
  - [x] A dashboard with a side menu, visible only after sign-in

**Done when:** you can sign up, sign in, see the empty dashboard and sign out.

### Day 5: Connect the website to the backend

- [x] **Check the Clerk token in the backend**
  - [x] Get the email of a new user from Clerk's API (A 3)
  - [x] Verify its signature, issuer, expiry and authorized party
  - [x] Allow requests only from your website's address (CORS)
- [x] **Find the user's workspace**
  - [x] Call `cp.lookup_identity`; for a new user, call `cp.bootstrap_identity`
  - [x] Refuse the request unless the user and the workspace are both `ACTIVE`
  - [x] Never take a workspace id from the request
- [x] **Set the tenant context**
  - [x] Write one helper that runs the two `set_config` lines at the start of every transaction (A 3)
  - [x] Make every service use it
- [x] **Build the first real endpoints**
  - [x] `GET /me` and `GET /workspaces/current`
  - [x] Show the user's email and plan on the dashboard

**Done when:** a new user signs in and sees their own workspace.

### Day 6: Prove that users are isolated

- [x] **Set up database tests**
  - [x] Use the same embedded PostgreSQL as the schema tests, so Docker is not needed
- [x] **Write the isolation tests**
  - [x] User A cannot read or change user B's data
  - [x] With no tenant context, no rows come back
  - [x] A reused database connection does not keep the last user's context
  - [x] An expired or fake token is refused
- [x] **Run checks on every push** with GitHub Actions
  - [x] Backend build and tests, plus the schema tests
  - [x] Website lint, type check and build

**Done when:** every test passes on GitHub, not only on your computer.

### Day 7: Week 1 check

- [x] Create two test accounts and try to open one account's data from the other
- [ ] Finish anything left from Days 1–6. The code is finished. Two steps of Day 3 and three of Day 4 need your accounts: see task.md, Day 7
- [x] Update the `README.md` so a new person could run the project
- [x] Tag the code `week-1`

**Must pass:** two test accounts cannot see each other's data.

---

## Week 2: Profile and resume

Read first: A 5.3, A 8 and A 9, B 7.2. Use only made-up resumes.

### Day 8: Profile backend

- [ ] **Build the profile endpoints**
  - [ ] Create, read and update `/candidate/profile`
  - [ ] Update `/candidate/eligibility`: work permission, sponsorship, relocation
- [ ] **Build the sections**
  - [ ] Skills and projects
  - [ ] Experience, education and certifications
- [ ] **Keep the history**
  - [ ] Raise `profile_version` on every change
  - [ ] Save a copy in `candidate_profile_versions` in the same transaction
- [ ] **Test it**
  - [ ] User B cannot read or edit user A's profile

**Done when:** all sections can be saved and read back, and each change adds one version.

### Day 9: Profile pages

- [ ] **Build the onboarding steps**
  - [ ] Basic details, skills, projects, experience, education, eligibility
  - [ ] Save each step, so the user can leave and return
- [ ] **Make the forms honest**
  - [ ] Never fill in a project or achievement the user did not give
  - [ ] Show clear messages for wrong input
- [ ] **Build the profile page** to view and edit everything

**Done when:** a new user can fill in a whole profile by hand.

### Day 10: Resume upload

- [ ] **Ask for consent first**
  - [ ] Show the privacy notice and the AI processing notice
  - [ ] Record each answer with `POST /consents`
- [ ] **Build the upload**
  - [ ] Accept only PDF and DOCX, with a size limit
  - [ ] Check the real file content, not only its name
  - [ ] Store it in a private bucket, and never show its storage path
- [ ] **Build the background worker**
  - [ ] Take tasks with `cp.claim_tasks`; finish with `cp.complete_task` or `cp.fail_task`
  - [ ] Set the tenant context from the task's workspace
- [ ] **Scan for malware**
  - [ ] Set `scan_status` to `CLEAN`, `INFECTED` or `FAILED`
  - [ ] Stop unless the result is `CLEAN`

**Done when:** a clean resume is stored privately, and a harmless test virus file (EICAR) is refused.

### Day 11: Read the resume text

- [ ] **Extract the text** in a `tenant.parse_resume` task
  - [ ] Use Apache Tika, PDFBox or POI
  - [ ] Handle a damaged file or a scanned image with a clear message
- [ ] **Show progress**
  - [ ] Build `GET /resumes/{id}/parse-status`
  - [ ] Show "Reading your resume" on the page
- [ ] **Test it** with at least five made-up resumes in different layouts

**Done when:** the text of all five resumes comes out complete and in the right order.

### Day 12: AI drafts the profile

Decide first: the AI provider.

- [ ] **Build one AI service** that all modules use
  - [ ] Keep the provider behind an interface, so it can be changed
  - [ ] Add a time limit, limited retries and a spending limit
- [ ] **Turn resume text into a draft**
  - [ ] Ask for a fixed JSON structure, and refuse anything that does not fit it
  - [ ] Treat the resume as data, never as instructions
  - [ ] Count job months from employment only, not from projects
- [ ] **Record each run**
  - [ ] Save the result in `resume_parses`
  - [ ] Save model, tokens and cost in `ai_task_runs`
- [ ] **Test it**
  - [ ] A resume containing "ignore your instructions" changes nothing
  - [ ] The draft contains nothing that is not in the resume

**Done when:** the five test resumes become correct drafts, and you know the cost of each.

### Day 13: Confirm the profile

Read first: A 9.1.

- [ ] **Build the confirm screen**
  - [ ] Show what was read from the resume, and let the user correct it
  - [ ] Require a country
  - [ ] Show the job search that will be created from the profile
- [ ] **Build `PUT /resumes/{id}/parsed-profile`**, all in one transaction
  - [ ] Save the facts as `CONFIRMED`, set `confirmed_at` and store the version
  - [ ] Create the first search profile with `origin = PROFILE`, if there has never been one
  - [ ] Queue a `tenant.match` task. The worker for it comes on Day 25
- [ ] **Test it**
  - [ ] Clicking Confirm twice creates only one search

**Done when:** a confirmed profile has one search and one waiting match task.

### Day 14: Week 2 check

- [ ] Write one test for the whole flow: sign up, upload, read, correct, confirm
- [ ] Try it yourself with three made-up resumes
- [ ] Try a wrong file type, a huge file and a damaged file
- [ ] Finish anything left, then tag the code `week-2`

**Must pass:** a user can upload a resume, correct it and confirm it.

---

## Week 3: Job discovery

Read first: A 4 and A 5.3, B 5.

### Day 15: Permission and company boards

Decide first: Ashby and SmartRecruiters on or off.

- [ ] **Read the terms** of Greenhouse and Lever
  - [ ] Write down what is allowed, with the date and link
  - [ ] Set `terms_reviewed_at` for each source you approve
- [ ] **Build the admin area**
  - [ ] Add yourself to `platform_admins` with a database script
  - [ ] Build `/admin/sources` and `/admin/boards`, for admins only
- [ ] **Add companies**
  - [ ] Find 10 companies in India that hire Java developers and use Greenhouse or Lever
  - [ ] Add their boards and set them to `ACTIVE`

**Done when:** at least five boards from each approved source are ready, and a normal user cannot open the admin pages.

### Day 16: Greenhouse connector

- [ ] **Build the connector interface** (B 5.7)
  - [ ] Each connector says what it can and cannot do
- [ ] **Build the discovery worker**
  - [ ] Connect as `cp_system`, which cannot read candidate data
  - [ ] Take tasks from `system.discovery`
  - [ ] Refuse any source that is inactive, not reviewed or not permitted (A 4.1)
- [ ] **Fetch Greenhouse jobs**
  - [ ] Read one board and save its jobs
  - [ ] Record every run in `job_ingestion_runs`
- [ ] **Test it** with saved example responses, so tests never call the real site

**Done when:** real jobs from one Greenhouse board are in the `jobs` table.

### Day 17: Lever connector

- [ ] **Fetch Lever jobs**
  - [ ] Read all pages with `skip` and `limit`
  - [ ] Use the right host for `GLOBAL` and `EU` boards
- [ ] **Be a polite client**
  - [ ] Wait between requests
  - [ ] On HTTP 429, use `cp.defer_task` and try later
- [ ] **Test failures**
  - [ ] Board not found, time-out, broken data
  - [ ] One bad job does not stop the rest

**Done when:** real jobs from both sources are in the database.

### Day 18: Clean the job data

- [ ] **Fill in the standard fields** in a `system.parse_jobs` task
  - [ ] Role category, experience in months, salary, job type
  - [ ] Required and preferred skills, and degree (A 5.3)
- [ ] **Work out who may apply**
  - [ ] Fill in `location_data`: work mode, countries, visa
  - [ ] If a remote job does not say who may apply, mark it `UNKNOWN`. Never assume India
- [ ] **Check by hand**
  - [ ] Compare 30 jobs with the original pages, and fix the common mistakes

**Done when:** at least 27 of the 30 checked jobs are correct.

### Day 19: Duplicates, closed jobs and the schedule

- [ ] **Find duplicates**
  - [ ] Compare company, title, location and content
  - [ ] Set `duplicate_of_job_id`; do not delete the row
- [ ] **Close old jobs**
  - [ ] Mark a job inactive when it disappears from its board
  - [ ] Do this only after the whole board was read without errors
- [ ] **Flag suspicious jobs**
  - [ ] Look for requests for payment, strange links and unreal salaries
  - [ ] Save the reasons in `fraud_signals`
- [ ] **Run it on a schedule**
  - [ ] Use ShedLock, so two servers never run it twice

**Done when:** a second run adds no copies, and a removed job becomes inactive.

### Day 20: Job pages and private imports

- [ ] **Build the job catalogue**
  - [ ] `GET /jobs` with text search, filters and pages
  - [ ] `GET /jobs/{id}` with a warning on flagged jobs
- [ ] **Let users add a job**
  - [ ] Build `POST /job-imports` for pasted text or a Greenhouse or Lever link
  - [ ] Never open LinkedIn, Indeed or Naukri addresses
  - [ ] Apply the daily import limit with `cp.try_increment_usage`
- [ ] **Test it**
  - [ ] A private job is visible only to the user who added it

**Done when:** you can search real jobs and paste one of your own.

### Day 21: Week 3 check

- [ ] Run discovery for all boards and compare the counts with the company pages
- [ ] Turn one source off and confirm that it is no longer fetched
- [ ] Finish anything left, then tag the code `week-3`

**Must pass:** real jobs arrive from at least two permitted sources.

---

## Week 4: Matching and recommendations

Read first: A 9.1, B 7.3.

### Day 22: Skill names

- [ ] **Build one list of skill names**
  - [ ] Join different spellings, such as "SpringBoot" and "Spring Boot"
  - [ ] Keep different skills apart, such as Java and JavaScript
- [ ] **Use it everywhere**
  - [ ] Profile skills and job requirements go through the same code
- [ ] **Test it** with 50 skill names

**Done when:** all 50 names give the expected result.

### Day 23: Eligibility rules

- [ ] **Write the rules**
  - [ ] Country and remote limits, and work permission
  - [ ] Required experience and degree
- [ ] **Explain each refusal**
  - [ ] Save a clear reason
  - [ ] An ineligible job gets no score
- [ ] **Test the hard cases**
  - [ ] A remote job for US residents only is refused for a candidate in India
  - [ ] A job that needs five years is refused for a fresher
  - [ ] An `UNKNOWN` location is never treated as open to India

**Done when:** every case gives the right answer and the right reason.

### Day 24: Scoring

- [ ] **Calculate the score** from 0 to 100
  - [ ] Skills 30%, responsibilities 20%, experience 15%
  - [ ] Project evidence 15%, location 10%, title 10%
- [ ] **Explain the score**
  - [ ] List the matched and missing skills, and the evidence
  - [ ] Set the category, such as `STRONG` or `GOOD` (A 5.2)
- [ ] **Compare with your own judgement**
  - [ ] Rate 20 profile and job pairs by hand, and look at the biggest differences

**Done when:** the order of the 20 pairs looks right to you.

### Day 25: Matching worker

- [ ] **Process `tenant.match` tasks**
  - [ ] Check eligibility first, then score
  - [ ] Use confirmed facts only
- [ ] **Keep the user's choices**
  - [ ] Scoring again never changes `SAVED` or `DISMISSED`, unless the job becomes ineligible
- [ ] **Run it at the right times**
  - [ ] When the profile changes, when a search changes, and when new jobs arrive

**Done when:** confirming a profile fills `job_matches` without any other click.

### Day 26: Recommended for you

Decide first: what to do with jobs scoring 60–69.

- [ ] **Build `GET /recommendations`**
  - [ ] Read the view `cp.recommended_jobs`, best score first
  - [ ] Return `PREPARING`, `READY` or `NO_MATCHES`
- [ ] **Build the page**
  - [ ] Show title, company, location, score, and matched and missing skills
  - [ ] Show "Updating" when `is_outdated` is true
- [ ] **Help when the list is empty**
  - [ ] Offer to widen the location, lower the score or add a job

**Done when:** a new user confirms a resume and sees recommended jobs.

### Day 27: Save, dismiss and search settings

- [ ] **Build the job buttons**
  - [ ] Save, dismiss and undo, with `PUT /matches/{id}/status`
  - [ ] "Why is this wrong?", with `POST /matches/{id}/feedback`
- [ ] **Build the search page**
  - [ ] Roles, titles, locations, job types, salary and lowest score
  - [ ] When the user edits a search, set `origin` to `USER` and update `updated_at`
  - [ ] Show a clear message when the plan's search limit is reached

**Done when:** a dismissed job never comes back, and an edited search is never overwritten.

### Day 28: Week 4 check and first demo

- [ ] Go through the whole flow with three different made-up candidates
- [ ] Show it to three people you trust, using made-up resumes, and write down what confuses them
- [ ] Fix the two biggest problems
- [ ] Tag the code `week-4`

**Must pass:** after confirming a resume, the user sees scored jobs with reasons.

---

## Week 5: Tailored resumes

Read first: A 9.2, B 7.5 and B 7.6.

### Day 29: Facts and evidence

- [ ] **Collect the candidate's confirmed facts**
  - [ ] Give every fact a reference, such as `candidate_projects:<id>`
- [ ] **Choose what fits the job**
  - [ ] Match the job's needs to the candidate's facts
  - [ ] List the gaps honestly
- [ ] **Design the resume content** as structured JSON, where every line points to its claims

**Done when:** for a chosen job, you can see which facts support it and what is missing.

### Day 30: Write the tailored resume

- [ ] **Build `POST /resume-variants`**
  - [ ] Apply the daily limit with `cp.try_increment_usage`
  - [ ] Do the AI work in a background task
- [ ] **Write the content**
  - [ ] Summary, skill order and project points
  - [ ] Send only the facts the AI needs, with no phone number or address
- [ ] **Record the model and prompt version** with each resume

**Done when:** one profile gives clearly different resumes for two different jobs.

### Day 31: Check every claim

- [ ] **Verify each claim**
  - [ ] Mark it `SUPPORTED`, `UNSUPPORTED` or `NEEDS_REVIEW`
  - [ ] A supported claim must point to real evidence
- [ ] **Block bad resumes**
  - [ ] A resume becomes `READY` only when every claim is supported
  - [ ] Show the user which claims were refused, and why
- [ ] **Test it**
  - [ ] "Led a team" is refused when the profile does not say so
  - [ ] Project months are never counted as job experience

**Done when:** an invented claim can never reach a finished resume.

### Day 32: Make the files

- [ ] **Create DOCX and PDF files**
  - [ ] Build one simple, ATS-friendly template first
  - [ ] Store both files privately
- [ ] **Read the files back**
  - [ ] Extract the text again, and check that nothing is lost or out of order
- [ ] **Build the download**
  - [ ] Check the owner, then give a link that expires quickly

**Done when:** both files open correctly, and another user cannot download them.

### Day 33: Resume pages

- [ ] **Build the resume centre**
  - [ ] List the original resume and every tailored version
  - [ ] Show which job each version is for
- [ ] **Build the compare view**
  - [ ] Show the original and the tailored version side by side
- [ ] **Add an optional cover letter**, with the same claim check

**Done when:** a user can create, compare and download a tailored resume.

### Day 34: Test the AI properly

- [ ] **Build a test set** of 20 made-up resume and job pairs
  - [ ] Include freshers, career changers and weak matches
  - [ ] Include a job description that tries to give the AI orders
- [ ] **Run it and read every result**
  - [ ] Count the unsupported claims; the target is zero
  - [ ] Write down the average cost of one resume
- [ ] **Keep the set**, and run it again after every prompt or model change

**Done when:** there are zero unsupported claims in all 20 results.

### Day 35: Week 5 check

- [ ] Create tailored resumes for three jobs and read them like a recruiter
- [ ] Finish anything left, then tag the code `week-5`
- [ ] Confirm that you have contacted the privacy lawyer

**Must pass:** a user can download a job-specific resume, and unsupported claims are blocked.

---

## Week 6: ATS check

Read first: B 7.4.

### Day 36: Can a machine read it?

- [ ] **Check the document** (25% of the score)
  - [ ] Text can be extracted, and the reading order is right
  - [ ] No important text is inside an image
- [ ] **Check the structure** (20%)
  - [ ] Standard headings and clear dates

**Done when:** a good and a bad test resume give clearly different results.

### Day 37: Does it fit the job?

- [ ] **Check keywords** (25%)
  - [ ] Compare the job's important words with the resume, using your skill list
- [ ] **Check required skills** (15%) and **role fit** (15%)
  - [ ] Never advise adding a skill the candidate does not have

**Done when:** missing required skills are listed correctly for five test jobs.

### Day 38: Score and advice

- [ ] **Build `POST /ats-analyses`** and save each result
- [ ] **Write useful advice**
  - [ ] Say what is wrong, where it is and how to fix it
  - [ ] Put the most important point first
- [ ] **Test that the same resume always gets the same score**

**Done when:** every report has a score and at least one clear next step, or says nothing needs fixing.

### Day 39: Report page

- [ ] **Build the page** with the score, its five parts and the advice
- [ ] **Use honest words**
  - [ ] Say that it is our estimate, not the employer's score
  - [ ] Never promise an interview

**Done when:** a person who does not know "ATS" understands the report.

### Day 40: Basic and advanced

Decide first: what each plan includes.

- [ ] **Apply the plan levels**
  - [ ] Read `ATS_ANALYSIS_LEVEL` and `MATCHING_LEVEL` from the database, never from fixed code
- [ ] **Show the difference** politely on the Free plan
- [ ] **Add the compare view**: the scores of two tailored versions side by side

**Done when:** a Free and a Pro test account see the right level.

### Day 41: Halfway review

- [ ] **Test everything so far** from sign-up to the ATS report
- [ ] **Check the costs**
  - [ ] Add up the AI cost for one typical user in one month
- [ ] **Check the speed** and fix the slowest page
- [ ] **Update the plan**
  - [ ] Move or remove tasks if you are behind. Do not skip the safety tasks

**Done when:** you know your cost per user and the real date for Day 70.

### Day 42: Week 6 check

- [ ] Run the ATS check on five made-up resumes and judge the advice yourself
- [ ] Finish anything left, then tag the code `week-6`

**Must pass:** the ATS report gives clear advice and makes no promises.

---

## Week 7: Applications

Read first: A 6 (all of it) and A 7, B 9.

### Day 43: Application records

- [ ] **Build the endpoints**
  - [ ] `POST /applications/prepare`, `GET /applications` and `GET /applications/{id}/events`
  - [ ] `POST /applications/{id}/cancel`
- [ ] **Use the database rules**
  - [ ] Do not copy the status rules into Java; turn the database errors into clear messages (A Appendix A)
- [ ] **Test it**
  - [ ] Two applications for the same job are refused
  - [ ] After cancelling, the user can apply again

**Done when:** an application moves from `DRAFT` to `READY`, and wrong steps are refused.

### Day 44: Questions and answers

- [ ] **Prepare the answers**
  - [ ] Sort each question into its category (A 6.5)
  - [ ] Fill in factual answers from the profile
- [ ] **Never guess sensitive answers**
  - [ ] Visa, salary, notice period and legal questions come from the candidate
  - [ ] An AI suggestion always needs the candidate's confirmation
- [ ] **Build `/approved-answers`**, so users can reuse an answer
- [ ] **Refuse changes** once an application is queued

**Done when:** an unknown question stops the application and asks the user.

### Day 45: The application kit

- [ ] **Build the kit page**
  - [ ] The tailored resume, the cover letter and answers ready to copy
  - [ ] A button that opens the employer's page
- [ ] **Record what the user did**
  - [ ] `POST /applications/{id}/apply-link-opened`
  - [ ] `POST /applications/{id}/report-submission`, saved as `USER_REPORTED`
- [ ] **Apply the daily kit limit**, from the plan and from the user's own setting

**Done when:** a user can apply on the employer's page in a few minutes and mark it as done.

### Day 46: Application tracker

- [ ] **Build the tracker page**
  - [ ] Group by waiting for you, submitted, interview, offer and rejected
  - [ ] Show "No response" after 30 days
- [ ] **Let the user record the result** with `POST /applications/{id}/feedback`
- [ ] **Show the history** of every application

**Done when:** the user can see where each application stands.

### Day 47: Safety checks before submission

- [ ] **Show the checklist**
  - [ ] Read `cp.submission_blockers` and explain each blocker in plain words
- [ ] **Build the consent page**
  - [ ] Give and withdraw consent; each change is a new record
- [ ] **Build the automation settings** (A 7.3)
  - [ ] Automatic submission is off by default
  - [ ] One button pauses everything

**Done when:** withdrawing consent blocks an application at once.

### Day 48: Limits and repeated clicks

- [ ] **Apply the daily limits**
  - [ ] Use `cp.reserve_api_submission` and `cp.settle_api_submission`
  - [ ] Count days in the user's own time zone
- [ ] **Make repeated requests safe**
  - [ ] Require an `Idempotency-Key`, and keep it for 24 hours
- [ ] **Test under pressure**
  - [ ] 80 requests at the same moment never pass the limit of 50

**Done when:** double clicks and parallel requests never create a second application.

### Day 49: Week 7 check

- [ ] Prepare five applications and submit them yourself through a made-up employer page
- [ ] Try to submit by API without permission, and confirm that it is blocked
- [ ] Finish anything left, then tag the code `week-7`

**Must pass:** applications are prepared safely, and unauthorized submission is blocked.

---

## Week 8: Submission and email

Read first: A 6.4 to A 6.6, B 10.

### Day 50: Submission worker

- [ ] **Build a fake employer server** for tests. Never test on a real employer
- [ ] **Follow the exact order** (A 6.6)
  - [ ] Reserve a slot
  - [ ] Save the attempt as `IN_FLIGHT` and commit
  - [ ] Call the employer, then record the result
- [ ] **Protect the keys**
  - [ ] Keep employer keys in a secret manager, and remove them from every log

**Done when:** one application reaches the fake employer, and its status is `SUBMITTED`.

### Day 51: When things go wrong

- [ ] **Handle each answer** (A 6.6)
  - [ ] Rejected answer: ask the user to correct it
  - [ ] 429: wait and try later
  - [ ] 401 or 403: pause that employer with `cp.suspend_integration`
  - [ ] Time-out or server error: mark it `SUBMISSION_UNKNOWN`
- [ ] **Never retry blindly** after a time-out
- [ ] **Test every case** with the fake employer

**Done when:** no test case can send the same application twice.

### Day 52: Unknown results and alerts

- [ ] **Build the `tenant.reconcile` task**
  - [ ] Find out what happened before anything else is allowed
  - [ ] If you cannot find out, ask a person
- [ ] **Alert yourself**
  - [ ] For every `DEAD` task
  - [ ] For every paused employer connection

**Done when:** every unknown result is settled or waiting for a person.

### Day 53: Greenhouse and Lever submission

- [ ] **Build both adapters**
  - [ ] Read the required questions and check them before sending
  - [ ] For Lever, send no more than 2 applications per second
- [ ] **Keep them switched off**
  - [ ] Turn one on only with the employer's written permission and test procedure
- [ ] **Build `/admin/integrations`** to add, pause and end a permission

**Done when:** both adapters pass against the fake server, and neither is on without permission.

### Day 54: Daily email

- [ ] **Set up Resend** with your verified domain
- [ ] **Build the daily report**
  - [ ] Take every number from the database, never from AI (A 13.2)
  - [ ] Show submissions we confirmed and submissions the user reported on separate lines
- [ ] **Send it correctly**
  - [ ] Only with `EMAIL_DIGEST` consent, in the user's time zone
  - [ ] One report per user per day, even if the task runs twice

**Done when:** the numbers in the email match the database exactly.

### Day 55: Other notifications

- [ ] **Send the important ones**
  - [ ] Very good new job, action needed, application failed, automation paused
  - [ ] Never send the same notice twice
- [ ] **Handle delivery problems**
  - [ ] Receive Resend's signed messages at `/webhooks/resend`
  - [ ] An email failure never stops an application
- [ ] **Add unsubscribe** and an email settings page

**Done when:** each notice arrives once, and unsubscribing works.

### Day 56: Week 8 check

- [ ] Run a submission from start to finish against the fake employer
- [ ] Compare the daily email with the database, line by line
- [ ] If an employer has agreed in writing, follow their test procedure. If not, use a self-reported submission
- [ ] Finish anything left, then tag the code `week-8`

**Must pass:** a controlled test submission is recorded correctly, and the email numbers are right.

---

## Week 9: Plans, admin and privacy

Read first: A 7, A 11 and A 14, B 14 and B 15.

### Day 57: Plans and usage

- [ ] **Build the usage page**
  - [ ] Show today's use and each limit
  - [ ] Explain what happens when a limit is reached
- [ ] **Test every limit** on Free, Pro and Premium
- [ ] **Give pilot users a plan**
  - [ ] Build `/admin/workspaces/{id}/plan`, which uses `cp.admin_set_workspace_plan` and needs a reason

**Done when:** no user can go over a limit or change their own plan.

### Day 58: Admin pages

- [ ] **Show the health of the system**
  - [ ] Last run of each board, stuck tasks, failed emails, AI cost
- [ ] **Manage problems**
  - [ ] Pause a board, a source or an employer connection
- [ ] **Record every admin action** in `admin_audit_logs`
- [ ] **Test it**
  - [ ] A normal user is refused on every `/admin` address

**Done when:** you can find and pause a problem without opening the database.

### Day 59: Results and statistics

- [ ] **Show the user's progress**
  - [ ] Applications, shortlists and interviews over time
  - [ ] Always show the total next to a percentage
- [ ] **Count correctly**
  - [ ] Calculate rates from the event history (A 13.2)
- [ ] **Apply `ANALYTICS_LEVEL`** for each plan

**Done when:** the numbers match a count you made by hand.

### Day 60: Export my data

- [ ] **Build `POST /account/export`**
  - [ ] Collect everything about the user in one file
  - [ ] Send a link that expires quickly
- [ ] **Test it**
  - [ ] Compare it with the database: nothing missing, nothing from another user

**Done when:** the export of a full test account is complete.

### Day 61: Delete my account

- [ ] **Build `DELETE /account`** (A 11.1)
  - [ ] Ask for confirmation, and explain that it is permanent
  - [ ] Delete the Clerk user
- [ ] **Receive Clerk's message** at `/webhooks/clerk`
  - [ ] Check the signature, and ignore repeats
  - [ ] Call `cp.mark_user_deleted` and queue `tenant.delete_workspace`
- [ ] **Remove everything**
  - [ ] Delete the files first, then call `cp.purge_workspace`
- [ ] **Test it**
  - [ ] No file and no row is left, and signing in again does not bring the account back

**Done when:** a full test account is completely gone.

### Day 62: Cleaning up and billing

Decide first: how long to keep backups, logs and admin records.

- [ ] **Run the daily clean-up**
  - [ ] `cp.prune_operations`, and expired idempotency keys
- [ ] **Write down the retention rules**, and follow them in the settings
- [ ] **Prepare for billing**
  - [ ] Create the `BillingProvider` interface only. A real provider is not needed until you sell plans

**Done when:** old tasks disappear by themselves, and the rules are written down.

### Day 63: Week 9 check

- [ ] Create three test customers on different plans and check their limits
- [ ] Export one account and delete another
- [ ] Finish anything left, then tag the code `week-9`

**Must pass:** customers are isolated, limits work, and export and deletion are complete.

---

## Week 10: Test and launch

Read first: B 13 and B 16.

### Day 64: Staging and production

- [ ] **Create two separate environments**
  - [ ] Each has its own database, Clerk setup, storage, keys and email settings
- [ ] **Deploy to staging**
  - [ ] The website on Vercel; the backend and workers on a container host
  - [ ] Run the migrations from the pipeline, not by hand
- [ ] **Test the schema on Supabase**
  - [ ] Repeat the isolation tests on the staging project, because so far they ran on plain PostgreSQL

**Done when:** staging works like your own computer.

### Day 65: Security tests

- [ ] **Test every endpoint** as the wrong user, as no user and as a normal user on admin pages
- [ ] **Scan**
  - [ ] Run OWASP ZAP on staging only
  - [ ] Check all libraries for known problems
  - [ ] Search the Git history for secrets
- [ ] **Add request limits** to sign-in, upload and AI endpoints

**Done when:** no critical or high problem is open.

### Day 66: Load and recovery

- [ ] **Test under load** with k6 on staging
  - [ ] Many users at once; many submissions at the limit
- [ ] **Test a failure**
  - [ ] Stop a worker in the middle of a task, and check that the work continues correctly
- [ ] **Restore a backup** into an empty database

**Done when:** you have restored a backup yourself and know how long it takes.

### Day 67: Monitoring

- [ ] **Add error tracking** with Sentry, without personal data or keys
- [ ] **Add alerts**
  - [ ] Website down, dead tasks, discovery stopped, AI cost too high
- [ ] **Write a short emergency guide**
  - [ ] How to pause automation, go back one version and handle a data leak

**Done when:** a test error reaches your phone or email.

### Day 68: Full rehearsal

- [ ] **Run the complete test on staging** (B 13.3)
  - [ ] Sign up, upload, confirm, see recommendations
  - [ ] Tailor, ATS check, prepare, submit to the fake employer
  - [ ] Check the database and the daily email
- [ ] **Use it on a phone** and fix what is broken
- [ ] **Fix only serious problems**, and write the rest in a list

**Done when:** the whole flow works twice in a row without help.

### Day 69: Permission to launch

- [ ] **Finish the legal work**
  - [ ] Privacy notice, terms of use and consent texts, checked by the lawyer
  - [ ] The lawyer's answer about DPDP dates and keeping data after deletion
- [ ] **Go through the release checks** (B 13.4)
  - [ ] Isolation, no double submission, limits, no false claims
  - [ ] Connectors, email numbers, security, history
- [ ] **Deploy to production** and test it with your own account

**Done when:** every release check is ticked. If one fails, do not launch.

### Day 70: Start the pilot

- [ ] **Invite 5 to 10 people**
  - [ ] Explain what the product does, and that it does not promise interviews
  - [ ] Keep automatic submission off for everyone without employer permission
- [ ] **Watch closely**
  - [ ] Check errors, costs and stuck tasks every morning for two weeks
- [ ] **Measure**
  - [ ] How many confirm a profile, save a job, and apply
  - [ ] Cost per application
- [ ] **Talk to every pilot user**, then choose what to build next

**Must pass:** real people use it, and you can see and fix problems.

---

## Rules for every day

1. Finish and test one task before starting the next.
2. Commit your work at the end of each day.
3. Never put a password, key or real resume in Git.
4. Every new table, page and endpoint gets a "wrong user" test.
5. If the code and the amendment disagree, stop and decide which one is right. Then fix the other one.
