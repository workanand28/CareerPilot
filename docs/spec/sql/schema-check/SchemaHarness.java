import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Applies the v1.1 reference schema to an embedded PostgreSQL and checks its guarantees. */
public class SchemaHarness {

    static int port;
    static int passed = 0;
    static final List<String> failures = new ArrayList<>();

    interface Body { void run(Connection c) throws Exception; }

    // ---------------------------------------------------------------- helpers
    static Connection connect(String user) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://localhost:" + port + "/postgres", user, "unused");
    }

    static void ctx(Connection c, UUID ws, UUID user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "select set_config('app.workspace_id', ?, true), set_config('app.user_id', ?, true)")) {
            ps.setString(1, ws == null ? "" : ws.toString());
            ps.setString(2, user == null ? "" : user.toString());
            ps.execute();
        }
    }

    /** Run body in one transaction with tenant context; commit on success, roll back on error. */
    static void tx(Connection c, UUID ws, UUID user, Body body) throws Exception {
        boolean auto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            ctx(c, ws, user);
            body.run(c);
            c.commit();
        } catch (Exception | AssertionError e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(auto);
        }
    }

    static PreparedStatement prep(Connection c, String sql, Object... params) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
        return ps;
    }

    static Object one(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prep(c, sql, params); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getObject(1) : null;
        }
    }

    static long count(Connection c, String sql, Object... params) throws SQLException {
        Object o = one(c, sql, params);
        return o == null ? -1 : ((Number) o).longValue();
    }

    static int exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prep(c, sql, params)) {
            return ps.executeUpdate();
        }
    }

    static List<Object[]> rows(Connection c, String sql, Object... params) throws SQLException {
        List<Object[]> out = new ArrayList<>();
        try (PreparedStatement ps = prep(c, sql, params); ResultSet rs = ps.executeQuery()) {
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                Object[] r = new Object[n];
                for (int i = 0; i < n; i++) r[i] = rs.getObject(i + 1);
                out.add(r);
            }
        }
        return out;
    }

    static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failures.add(name + " :: " + detail);
            System.out.println("FAIL  " + name + " :: " + detail);
        }
    }

    static void ok(String name, Connection c, UUID ws, UUID user, Body body) {
        try {
            tx(c, ws, user, body);
            check(name, true, "");
        } catch (AssertionError e) {
            check(name, false, e.getMessage());
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static void expectState(String name, String sqlState, Connection c, UUID ws, UUID user, Body body) {
        try {
            tx(c, ws, user, body);
            check(name, false, "expected SQLSTATE " + sqlState + " but statement succeeded");
        } catch (SQLException e) {
            check(name, sqlState.equals(e.getSQLState()), "got " + e.getSQLState() + ": " + e.getMessage());
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static void eq(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError(what + ": expected " + expected + " but was " + actual);
    }

    static UUID uuid(Object o) { return (UUID) o; }

    /** What the webhook handler does before calling cp.apply_billing_event. */
    static void record(Connection c, String eventId) throws SQLException {
        exec(c, "insert into cp.inbound_webhooks (provider, event_id, event_type) values ('BILLING', ?, 'subscription.updated')", eventId);
    }

    /** What PUT /resumes/{id}/parsed-profile does (amendment 9.1). Returns the number of searches created. */
    static int confirmProfile(Connection c, UUID ws) throws SQLException {
        exec(c, """
            insert into cp.candidate_profiles (workspace_id, full_name, confirmed_at) values (?, 'Ravi', now())
            on conflict (workspace_id) do update
               set confirmed_at = now(), profile_version = cp.candidate_profiles.profile_version + 1""", ws);
        int created = exec(c, """
            insert into cp.search_profiles (workspace_id, profile_id, name, origin, role_categories, locations, remote_scopes)
            select p.workspace_id, p.id, 'Recommended for you', 'PROFILE', '{JAVA_BACKEND,SPRING_BOOT}',
                   '[{"country":"IN","city":"Pune"}]', '{REMOTE_INDIA,REMOTE_WORLDWIDE,HYBRID,OFFICE}'
              from cp.candidate_profiles p
             where not exists (select 1 from cp.search_profiles)""");
        exec(c, """
            insert into cp.task_queue (queue, workspace_id, payload, dedupe_key)
            select 'tenant.match', s.workspace_id, jsonb_build_object('searchProfileId', s.id),
                   concat_ws(':', 'match', s.id, p.profile_version, extract(epoch from s.updated_at))
              from cp.search_profiles s join cp.candidate_profiles p on p.id = s.profile_id
             where s.archived_at is null
            on conflict (queue, dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING') do nothing""");
        return created;
    }

    /** How the matching worker writes a result: the candidate's own choice survives a new score. */
    static UUID score(Connection c, UUID ws, UUID search, UUID job, Integer score) throws SQLException {
        return uuid(one(c, """
            insert into cp.job_matches as m (workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                             score, eligibility, status)
            select ?, ?, ?, p.profile_version, 's1', x.score, '{}', case when x.score is null then 'INELIGIBLE' else 'ELIGIBLE' end
              from cp.candidate_profiles p, (select ?::int as score) x
            on conflict (search_profile_id, job_id) do update
               set profile_version = excluded.profile_version, score = excluded.score, updated_at = now(),
                   status = case when excluded.status = 'ELIGIBLE' and m.status in ('DISMISSED', 'SAVED')
                                 then m.status else excluded.status end
            returning id""", ws, search, job, score));
    }

    static Object recommended(Connection c) throws SQLException {
        return one(c, "select coalesce(string_agg(title, ',' order by score desc), '') from cp.recommended_jobs");
    }

    static Object billing(Connection c, String eventId, int minute, String sub, String plan, String status) throws SQLException {
        return one(c, "select cp.apply_billing_event(?, timestamptz '2026-12-14 00:00+00' + make_interval(mins => ?), 'TESTPAY', ?, ?, ?)",
                eventId, minute, sub, plan, status);
    }

    static String blockers(Connection c, UUID application) throws SQLException {
        return (String) one(c, "select array_to_string(cp.submission_blockers(?), ',')", application);
    }

    // ------------------------------------------------------------------- main
    public static void main(String[] args) throws Exception {
        String schema = Files.readString(Path.of(args[0]));
        try (EmbeddedPostgres pg = EmbeddedPostgres.builder().start()) {
            port = pg.getPort();
            try (Connection su = DriverManager.getConnection(
                    "jdbc:postgresql://localhost:" + port + "/postgres?preferQueryMode=simple", "postgres", "unused")) {
                System.out.println("PostgreSQL " + one(su, "show server_version"));
                try (Statement st = su.createStatement()) {
                    st.execute(schema);
                }
                check("schema applies cleanly as a single script", true, "");
                // Re-running PART 0 alone must be harmless (idempotent role bootstrap).
                String part0 = schema.substring(0, schema.indexOf("SET ROLE cp_owner;"));
                try (Statement st = su.createStatement()) {
                    st.execute(part0);
                }
                check("PART 0 (roles + schema) is re-runnable", true, "");
                runTests(su);
            }
        }
        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failures.size());
        failures.forEach(f -> System.out.println("  - " + f));
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    static void runTests(Connection su) throws Exception {
        LocalDate day = LocalDate.of(2026, 12, 14);

        // ---------------------------------------------------- ownership facts
        check("cp_app is not superuser and has no BYPASSRLS",
                count(su, "select count(*) from pg_roles where rolname='cp_app' and not rolsuper and not rolbypassrls") == 1, "");
        check("every cp table is owned by cp_owner",
                count(su, "select count(*) from pg_tables where schemaname='cp' and tableowner <> 'cp_owner'") == 0, "");
        check("cp_owner cannot log in",
                count(su, "select count(*) from pg_roles where rolname='cp_owner' and not rolcanlogin") == 1, "");
        check("no cp function is executable by PUBLIC",
                count(su, """
                    select count(*) from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                     where n.nspname = 'cp' and has_function_privilege('public', p.oid, 'EXECUTE')""") == 0,
                "PUBLIC can execute some cp function");

        check("every table with a workspace_id has row-level security enabled",
                count(su, """
                    select count(*) from pg_class t join pg_namespace n on n.oid = t.relnamespace
                      join pg_attribute a on a.attrelid = t.oid and a.attname = 'workspace_id' and not a.attisdropped
                     where n.nspname = 'cp' and t.relkind = 'r' and not t.relrowsecurity""") == 0, "");

        Connection app = connect("cp_app");
        Connection appB = connect("cp_app");
        Connection sys = connect("cp_system");

        // ------------------------------------------------ 1. identity bootstrap
        UUID[] a = new UUID[2], b = new UUID[2];
        ok("bootstrap_identity creates user + workspace + OWNER membership", app, null, null, c -> {
            List<Object[]> r = rows(c, "select user_id, workspace_id, member_role, workspace_created from cp.bootstrap_identity('user_A','a@example.test')");
            eq(1, r.size(), "rows");
            eq("OWNER", r.get(0)[2], "role");
            eq(true, r.get(0)[3], "created");
            a[0] = uuid(r.get(0)[0]); a[1] = uuid(r.get(0)[1]);
        });
        ok("bootstrap_identity is idempotent for the same Clerk user", app, null, null, c -> {
            List<Object[]> r = rows(c, "select user_id, workspace_id, workspace_created from cp.bootstrap_identity('user_A','a@example.test')");
            eq(a[0], r.get(0)[0], "user"); eq(a[1], r.get(0)[1], "workspace"); eq(false, r.get(0)[2], "created");
        });
        ok("second user gets a separate workspace", app, null, null, c -> {
            List<Object[]> r = rows(c, "select user_id, workspace_id from cp.bootstrap_identity('user_B','b@example.test')");
            b[0] = uuid(r.get(0)[0]); b[1] = uuid(r.get(0)[1]);
            if (b[1].equals(a[1])) throw new AssertionError("same workspace");
        });
        {
            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<UUID>> fs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                fs.add(pool.submit(() -> {
                    try (Connection c = connect("cp_app")) {
                        go.await();
                        return uuid(one(c, "select workspace_id from cp.bootstrap_identity('user_C','c@example.test')"));
                    }
                }));
            }
            go.countDown();
            Set<UUID> ws = new HashSet<>();
            String err = "";
            for (Future<UUID> f : fs) {
                try { ws.add(f.get()); } catch (Exception e) { err = e.toString(); }
            }
            pool.shutdown();
            long members = count(su, "select count(*) from cp.workspace_members m join cp.users u on u.id=m.user_id where u.clerk_user_id='user_C'");
            check("8 concurrent first requests for one user create exactly one workspace",
                    err.isEmpty() && ws.size() == 1 && members == 1, "distinct=" + ws.size() + " members=" + members + " " + err);
        }
        ok("lookup_identity returns the workspace and creates nothing", app, null, null, c -> {
            long before = count(su, "select count(*) from cp.users");
            eq(0L, count(c, "select count(*) from cp.lookup_identity('nobody')"), "unknown rows");
            eq(a[1], one(c, "select workspace_id from cp.lookup_identity('user_A')"), "workspace");
            eq(before, count(su, "select count(*) from cp.users"), "users after");
        });
        expectState("cp_app has no access to platform_admins", "42501", app, a[1], a[0],
                c -> count(c, "select count(*) from cp.platform_admins"));

        UUID wsA = a[1], userA = a[0], wsB = b[1], userB = b[0];

        // ---------------------------------------------------- 2. tenant isolation
        UUID[] profA = new UUID[1], profB = new UUID[1];
        ok("workspace A creates its candidate profile", app, wsA, userA, c ->
                profA[0] = uuid(one(c, "insert into cp.candidate_profiles (workspace_id, full_name) values (?, 'Asha') returning id", wsA)));
        ok("workspace B creates its candidate profile", app, wsB, userB, c ->
                profB[0] = uuid(one(c, "insert into cp.candidate_profiles (workspace_id, full_name) values (?, 'Bala') returning id", wsB)));
        ok("no tenant context = no rows (fail closed)", app, null, null, c -> {
            eq(0L, count(c, "select count(*) from cp.candidate_profiles"), "visible profiles");
            if (count(su, "select count(*) from cp.candidate_profiles") < 2) throw new AssertionError("setup rows missing");
        });
        ok("workspace B cannot see A's profile", app, wsB, userB, c ->
                eq(0L, count(c, "select count(*) from cp.candidate_profiles where id = ?", profA[0]), "visible"));
        ok("workspace B cannot update or delete A's profile (0 rows)", app, wsB, userB, c -> {
            eq(0, exec(c, "update cp.candidate_profiles set full_name='x' where id = ?", profA[0]), "updated");
            eq(0, exec(c, "delete from cp.candidate_profiles where id = ?", profA[0]), "deleted");
        });
        expectState("workspace B cannot insert a row tagged with A's workspace_id", "42501", app, wsB, userB, c ->
                exec(c, "insert into cp.candidate_skills (workspace_id, profile_id, skill_name) values (?, ?, 'Java')", wsA, profA[0]));
        expectState("composite FK rejects B's skill pointing at A's profile", "23503", app, wsB, userB, c ->
                exec(c, "insert into cp.candidate_skills (workspace_id, profile_id, skill_name) values (?, ?, 'Java')", wsB, profA[0]));
        ok("context set with set_config(..., true) does not survive commit", app, wsA, userA, c -> {
            eq(1L, count(c, "select count(*) from cp.candidate_profiles"), "inside tx");
            c.commit();
            eq(0L, count(c, "select count(*) from cp.candidate_profiles"), "after commit");
            eq(null, one(c, "select cp.current_workspace_id()"), "workspace id after commit");
        });
        expectState("cp_system cannot read candidate profiles", "42501", sys, null, null, c ->
                count(c, "select count(*) from cp.candidate_profiles"));
        expectState("cp_system cannot read applications", "42501", sys, null, null, c ->
                count(c, "select count(*) from cp.applications"));

        // --------------------------------------------- 3. registry + admin writes
        exec(su, "insert into cp.platform_admins (user_id, granted_by) values (?, 'harness')", userA);
        UUID ghSource = uuid(one(su, "select id from cp.job_sources where code='GREENHOUSE'"));
        UUID manualSource = uuid(one(su, "select id from cp.job_sources where code='MANUAL'"));
        UUID[] board = new UUID[2], integration = new UUID[2];
        expectState("non-admin cannot add a company board", "42501", app, wsB, userB, c ->
                exec(c, "insert into cp.company_boards (source_id, board_token, status) values (?, 'acme', 'ACTIVE')", ghSource));
        ok("non-admin update of job_sources changes 0 rows", app, wsB, userB, c ->
                eq(0, exec(c, "update cp.job_sources set is_active = false"), "updated"));
        ok("platform admin can add a board and an ACTIVE employer integration", app, wsA, userA, c -> {
            board[0] = uuid(one(c, "insert into cp.company_boards (source_id, board_token, status) values (?, 'acme', 'ACTIVE') returning id", ghSource));
            integration[0] = uuid(one(c, """
                insert into cp.employer_integrations (board_id, status, secret_reference, agreement_reference,
                       test_procedure_reference, activated_at)
                values (?, 'ACTIVE', 'sm://careerpilot/acme', 'AGR-001', 'TP-001', now()) returning id""", board[0]));
            board[1] = uuid(one(c, "insert into cp.company_boards (source_id, board_token, status) values (?, 'other', 'ACTIVE') returning id", ghSource));
            integration[1] = uuid(one(c, """
                insert into cp.employer_integrations (board_id, status, secret_reference, agreement_reference,
                       test_procedure_reference, activated_at)
                values (?, 'ACTIVE', 'sm://careerpilot/other', 'AGR-009', 'TP-009', now()) returning id""", board[1]));
        });
        expectState("second ACTIVE integration for the same board is rejected", "23505", app, wsA, userA, c ->
                exec(c, """
                    insert into cp.employer_integrations (board_id, status, secret_reference, agreement_reference,
                           test_procedure_reference, activated_at)
                    values (?, 'ACTIVE', 'sm://x', 'AGR-002', 'TP-002', now())""", board[0]));
        expectState("ACTIVE integration without a test procedure is rejected", "23514", app, wsA, userA, c ->
                exec(c, """
                    insert into cp.employer_integrations (board_id, status, secret_reference, agreement_reference, activated_at)
                    values (?, 'ACTIVE', 'sm://y', 'AGR-003', now())""", board[0]));
        ok("any user can suggest a board; repeats only bump the count", app, wsB, userB, c -> {
            UUID s1 = uuid(one(c, "select cp.suggest_company_board('LEVER', 'newco')"));
            UUID s2 = uuid(one(c, "select cp.suggest_company_board('LEVER', 'newco')"));
            eq(s1, s2, "same board");
            eq(2L, count(c, "select suggestion_count from cp.company_boards where id = ?", s1), "count");
            eq("SUGGESTED", one(c, "select status from cp.company_boards where id = ?", s1), "status");
        });
        ok("the same board name on Lever's EU host is a separate board", app, wsB, userB, c -> {
            Object global = one(c, "select cp.suggest_company_board('LEVER', 'newco')");
            Object eu = one(c, "select cp.suggest_company_board('LEVER', 'newco', 'EU')");
            if (global.equals(eu)) throw new AssertionError("same board for GLOBAL and EU");
        });
        expectState("boards cannot be suggested for RESTRICTED sources", "22023", app, wsB, userB, c ->
                one(c, "select cp.suggest_company_board('LINKEDIN', 'x')"));

        // ------------------------------------------------------------ 4. jobs
        UUID[] job = new UUID[4];
        ok("cp_system inserts shared catalogue jobs", sys, null, null, c -> {
            for (int i = 0; i < 3; i++) {
                job[i] = uuid(one(c, """
                    insert into cp.jobs (source_id, board_id, external_job_id, company_name, title, description, application_url)
                    values (?, ?, ?, 'Acme', 'Java Backend Developer', 'Spring Boot REST APIs', 'https://example.test/apply')
                    returning id""", ghSource, board[0], "gh-" + i));
            }
        });
        expectState("cp_system cannot write a private (workspace-owned) job", "42501", sys, null, null, c ->
                exec(c, "insert into cp.jobs (source_id, owner_workspace_id, external_job_id, company_name, title, application_url) values (?, ?, 'x', 'X', 'X', 'https://x')", manualSource, wsA));
        ok("workspace A imports a private job (pasted text)", app, wsA, userA, c ->
                job[3] = uuid(one(c, """
                    insert into cp.jobs (source_id, owner_workspace_id, external_job_id, company_name, title, description,
                                         application_url, origin_url)
                    values (?, ?, 'sha-1', 'Globex', 'Software Engineer', 'pasted text', 'https://globex.example/careers',
                            'https://www.linkedin.com/jobs/view/1') returning id""", manualSource, wsA)));
        expectState("a salary without currency and period is rejected", "23514", app, wsA, userA, c ->
                exec(c, "update cp.jobs set salary_min = 600000 where id = ?", job[3]));
        ok("a salary with currency and period is stored", app, wsA, userA, c ->
                eq(1, exec(c, "update cp.jobs set salary_min = 600000, salary_max = 900000, salary_currency = 'INR', salary_period = 'YEAR' where id = ?", job[3]), "updated"));
        ok("workspace B cannot see A's private job; both see shared jobs", app, wsB, userB, c -> {
            eq(0L, count(c, "select count(*) from cp.jobs where id = ?", job[3]), "private visible to B");
            eq(3L, count(c, "select count(*) from cp.jobs where owner_workspace_id is null"), "shared visible to B");
        });
        ok("cp_system cannot see private jobs", sys, null, null, c ->
                eq(0L, count(c, "select count(*) from cp.jobs where id = ?", job[3]), "visible"));
        expectState("cp_app cannot insert a shared catalogue job", "42501", app, wsB, userB, c ->
                exec(c, "insert into cp.jobs (source_id, external_job_id, company_name, title, application_url) values (?, 'z', 'Z', 'Z', 'https://z')", ghSource));
        ok("cp_app cannot modify shared jobs (0 rows)", app, wsA, userA, c ->
                eq(0, exec(c, "update cp.jobs set title='hacked' where id = ?", job[0]), "updated"));
        ok("full-text search column is generated", app, wsA, userA, c ->
                eq(3L, count(c, "select count(*) from cp.jobs where search_vector @@ to_tsquery('english','spring & boot') and owner_workspace_id is null"), "fts hits"));

        // ------------------------------------------- 5. search-profile entitlement
        UUID[] sp = new UUID[2];
        ok("FREE plan: first search profile allowed", app, wsB, userB, c ->
                sp[0] = uuid(one(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) values (?, ?, 'Java', '{JAVA_BACKEND}') returning id", wsB, profB[0])));
        expectState("FREE plan: second active search profile rejected (CPQ01)", "CPQ01", app, wsB, userB, c ->
                exec(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) values (?, ?, 'SWE', '{SOFTWARE_ENGINEERING}')", wsB, profB[0]));
        ok("archiving frees the slot", app, wsB, userB, c -> {
            exec(c, "update cp.search_profiles set archived_at = now() where id = ?", sp[0]);
            sp[1] = uuid(one(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) values (?, ?, 'SWE', '{SOFTWARE_ENGINEERING}') returning id", wsB, profB[0]));
        });
        expectState("un-archiving past the limit is rejected", "CPQ01", app, wsB, userB, c ->
                exec(c, "update cp.search_profiles set archived_at = null where id = ?", sp[0]));
        expectState("cp_app cannot change a workspace's plan directly", "42501", app, wsA, userA, c ->
                exec(c, "update cp.workspaces set plan_code = 'PREMIUM' where id = ?", wsA));
        expectState("cp_app cannot write subscriptions directly", "42501", app, wsA, userA, c ->
                exec(c, "insert into cp.subscriptions (workspace_id, plan_code, provider, provider_subscription_id, status, last_event_at) values (?, 'PREMIUM', 'x', 'x', 'ACTIVE', now())", wsA));
        expectState("a billing event that was never recorded is rejected", "22023", app, wsA, null, c ->
                billing(c, "evt-none", 1, "sub-A", "PRO", "ACTIVE"));
        ok("a recorded billing event upgrades the workspace once and is audited", app, wsA, null, c -> {
            record(c, "evt-1");
            eq("APPLIED", billing(c, "evt-1", 1, "sub-A", "PRO", "ACTIVE"), "first delivery");
            eq("DUPLICATE", billing(c, "evt-1", 1, "sub-A", "PRO", "ACTIVE"), "second delivery");
            eq("PRO", one(c, "select plan_code from cp.workspaces where id = ?", wsA), "plan");
            eq(1L, count(c, "select count(*) from cp.audit_logs where action = 'SUBSCRIPTION_CHANGED'"), "audit rows");
        });
        expectState("a subscription cannot be moved to another workspace", "42501", app, wsB, null, c -> {
            record(c, "evt-2");
            billing(c, "evt-2", 2, "sub-A", "PREMIUM", "ACTIVE");
        });
        UUID[] idE = new UUID[2];
        ok("late billing events are STALE; cancelling the newest subscription returns to FREE", app, null, null, c -> {
            List<Object[]> r = rows(c, "select user_id, workspace_id from cp.bootstrap_identity('user_E','e@example.test')");
            idE[0] = uuid(r.get(0)[0]); idE[1] = uuid(r.get(0)[1]);
            ctx(c, idE[1], null);
            for (String ev : List.of("evt-e1", "evt-e2", "evt-e3")) record(c, ev);
            eq("APPLIED", billing(c, "evt-e1", 10, "sub-E", "PREMIUM", "ACTIVE"), "activate");
            eq("APPLIED", billing(c, "evt-e2", 20, "sub-E", "PREMIUM", "CANCELLED"), "cancel");
            eq("STALE", billing(c, "evt-e3", 15, "sub-E", "PREMIUM", "ACTIVE"), "late event");
            eq("FREE", one(c, "select plan_code from cp.workspaces where id = ?", idE[1]), "plan");
        });
        expectState("a non-admin cannot grant a plan", "42501", app, wsB, userB, c ->
                one(c, "select cp.admin_set_workspace_plan(?, 'PRO', 'self-service')", wsB));
        ok("a platform admin can grant a plan; the grant is audited", app, wsA, userA, c -> {
            one(c, "select cp.admin_set_workspace_plan(?, 'PRO', 'pilot user')", idE[1]);
            eq(1L, count(c, "select count(*) from cp.admin_audit_logs where action = 'SET_WORKSPACE_PLAN' and target_id = ?", idE[1].toString()), "audit rows");
        });
        ok("the admin grant changed the plan", app, idE[1], idE[0], c ->
                eq("PRO", one(c, "select plan_code from cp.workspaces where id = ?", idE[1]), "plan"));
        ok("PRO plan allows three search profiles", app, wsA, userA, c -> {
            for (String n : List.of("One", "Two", "Three"))
                exec(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) values (?, ?, ?, '{JAVA_BACKEND}')", wsA, profA[0], n);
        });
        expectState("PRO plan: fourth search profile rejected", "CPQ01", app, wsA, userA, c ->
                exec(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) values (?, ?, 'Four', '{JAVA_BACKEND}')", wsA, profA[0]));
        UUID spA = uuid(one(su, "select id from cp.search_profiles where workspace_id = ? and name = 'One'", wsA));

        // ----------------------------------------------------------- 6. matching
        UUID[] match = new UUID[1];
        ok("eligible match with score; ineligible match without score", app, wsA, userA, c -> {
            match[0] = uuid(one(c, """
                insert into cp.job_matches (workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                            score, category, eligibility, status)
                values (?, ?, ?, 1, 's1', 86, 'STRONG', '{"eligible":true}', 'ELIGIBLE') returning id""", wsA, spA, job[0]));
            exec(c, """
                insert into cp.job_matches (workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                            eligibility, status)
                values (?, ?, ?, 1, 's1', '{"eligible":false}', 'INELIGIBLE')""", wsA, spA, job[1]);
        });
        expectState("an INELIGIBLE match cannot carry a score", "23514", app, wsA, userA, c ->
                exec(c, """
                    insert into cp.job_matches (workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                                score, eligibility, status)
                    values (?, ?, ?, 1, 's1', 75, '{}', 'INELIGIBLE')""", wsA, spA, job[2]));

        // -------------------------------------------- 7. resumes and claims
        UUID[] resume = new UUID[1];
        expectState("a file that has not passed the malware scan cannot be parsed", "23514", app, wsA, userA, c -> {
            UUID x = uuid(one(c, """
                insert into cp.resume_documents (workspace_id, original_filename, storage_key, mime_type, size_bytes, file_sha256, scan_status)
                values (?, 'bad.pdf', 'ws/a/bad.pdf', 'application/pdf', 1000, repeat('c', 64), 'INFECTED') returning id""", wsA));
            exec(c, "update cp.resume_documents set parser_status='PARSING' where id = ?", x);
        });
        ok("resume upload; status columns updatable", app, wsA, userA, c -> {
            resume[0] = uuid(one(c, """
                insert into cp.resume_documents (workspace_id, original_filename, storage_key, mime_type, size_bytes, file_sha256)
                values (?, 'cv.pdf', 'ws/a/cv.pdf', 'application/pdf', 1000, repeat('a', 64)) returning id""", wsA));
            eq(1, exec(c, "update cp.resume_documents set parser_status='PARSED', scan_status='CLEAN' where id = ?", resume[0]), "updated");
        });
        expectState("original resume storage_key is immutable for cp_app", "42501", app, wsA, userA, c ->
                exec(c, "update cp.resume_documents set storage_key = 'other' where id = ?", resume[0]));
        expectState("original resume hash is immutable for cp_app", "42501", app, wsA, userA, c ->
                exec(c, "update cp.resume_documents set file_sha256 = repeat('b', 64) where id = ?", resume[0]));
        UUID[] variant = new UUID[1];
        ok("variant with a SUPPORTED claim that cites evidence", app, wsA, userA, c -> {
            variant[0] = uuid(one(c, """
                insert into cp.resume_variants (workspace_id, profile_id, job_id, source_resume_id, template_code,
                                                content_json, prompt_version, model_id)
                values (?, ?, ?, ?, 'ATS_CLASSIC', '{}', 'tailor-v1', 'claude-opus-5-5') returning id""", wsA, profA[0], job[0], resume[0]));
            exec(c, """
                insert into cp.variant_claims (workspace_id, variant_id, claim_key, claim_text, evidence_refs, verification_status)
                values (?, ?, 'p1.b1', 'Built REST APIs with Spring Boot', '["candidate_projects:1"]', 'SUPPORTED')""", wsA, variant[0]);
        });
        expectState("a SUPPORTED claim without evidence is rejected", "23514", app, wsA, userA, c ->
                exec(c, """
                    insert into cp.variant_claims (workspace_id, variant_id, claim_key, claim_text, evidence_refs, verification_status)
                    values (?, ?, 'p1.b2', 'Led a team of 10', '[]', 'SUPPORTED')""", wsA, variant[0]));
        expectState("a variant cannot be READY without both rendered files", "23514", app, wsA, userA, c ->
                exec(c, "update cp.resume_variants set status='READY', pdf_storage_key='x.pdf' where id = ?", variant[0]));

        UUID[] variant2 = new UUID[1];
        ok("a variant for another job with one claim still under review", app, wsA, userA, c -> {
            variant2[0] = uuid(one(c, """
                insert into cp.resume_variants (workspace_id, profile_id, job_id, source_resume_id, template_code,
                                                content_json, prompt_version, model_id)
                values (?, ?, ?, ?, 'ATS_CLASSIC', '{}', 'tailor-v1', 'claude-opus-5-5') returning id""", wsA, profA[0], job[2], resume[0]));
            exec(c, """
                insert into cp.variant_claims (workspace_id, variant_id, claim_key, claim_text, evidence_refs, verification_status)
                values (?, ?, 'p1.b1', 'Built REST APIs', '["candidate_projects:1"]', 'SUPPORTED'),
                       (?, ?, 'p1.b2', 'Led a team', '[]', 'NEEDS_REVIEW')""", wsA, variant2[0], wsA, variant2[0]);
        });
        String ready = "update cp.resume_variants set status='READY', pdf_storage_key='v2.pdf', docx_storage_key='v2.docx' where id = ?";
        expectState("a variant with an unverified claim cannot become READY", "CPS02", app, wsA, userA, c ->
                exec(c, ready, variant2[0]));
        expectState("a variant with no claims cannot become READY", "CPS02", app, wsA, userA, c -> {
            UUID x = uuid(one(c, """
                insert into cp.resume_variants (workspace_id, profile_id, job_id, template_code, content_json, prompt_version, model_id)
                values (?, ?, ?, 'ATS_CLASSIC', '{}', 'tailor-v1', 'claude-opus-5-5') returning id""", wsA, profA[0], job[2]));
            exec(c, ready, x);
        });
        ok("the variant becomes READY once every claim is SUPPORTED", app, wsA, userA, c -> {
            exec(c, "update cp.variant_claims set verification_status='SUPPORTED', evidence_refs='[\"candidate_experiences:1\"]' where variant_id = ? and claim_key='p1.b2'", variant2[0]);
            eq(1, exec(c, ready, variant2[0]), "updated");
        });
        expectState("the content of a READY variant cannot change", "CPS02", app, wsA, userA, c ->
                exec(c, "update cp.resume_variants set content_json='{\"x\":1}' where id = ?", variant2[0]));
        expectState("a READY variant cannot gain another claim", "CPS02", app, wsA, userA, c ->
                exec(c, """
                    insert into cp.variant_claims (workspace_id, variant_id, claim_key, claim_text, verification_status)
                    values (?, ?, 'p1.b3', 'Won an award', 'UNSUPPORTED')""", wsA, variant2[0]));

        // ---------------------------------------- 8. applications state machine
        UUID[] app1 = new UUID[1], app2 = new UUID[1], app3 = new UUID[1];
        ok("application starts as DRAFT and logs an event", app, wsA, userA, c -> {
            app1[0] = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id, match_id) values (?, ?, ?, ?) returning id", wsA, profA[0], job[0], match[0]));
            eq(1L, count(c, "select count(*) from cp.application_events where application_id = ?", app1[0]), "events");
            eq("USER", one(c, "select actor_kind from cp.application_events where application_id = ?", app1[0]), "actor");
        });
        expectState("second live application for the same job is rejected", "23505", app, wsA, userA, c ->
                exec(c, "insert into cp.applications (workspace_id, profile_id, job_id) values (?, ?, ?)", wsA, profA[0], job[0]));
        expectState("illegal transition DRAFT -> SUBMISSION_QUEUED (CPS01)", "CPS01", app, wsA, userA, c ->
                exec(c, "update cp.applications set status='SUBMISSION_QUEUED' where id = ?", app1[0]));
        expectState("a new application cannot start as READY", "CPS01", app, wsA, userA, c ->
                exec(c, "insert into cp.applications (workspace_id, profile_id, job_id, status) values (?, ?, ?, 'READY')", wsA, profA[0], job[2]));
        ok("cancel sets cancelled_at and frees the job for a new application", app, wsA, userA, c -> {
            exec(c, "update cp.applications set status='CANCELLED' where id = ?", app1[0]);
            if (one(c, "select cancelled_at from cp.applications where id = ?", app1[0]) == null) throw new AssertionError("cancelled_at null");
            app2[0] = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id) values (?, ?, ?) returning id", wsA, profA[0], job[0]));
        });
        ok("self-submit path: DRAFT -> PREPARING -> READY -> SUBMITTED (USER_REPORTED)", app, wsA, userA, c -> {
            exec(c, "update cp.applications set status='PREPARING', resume_variant_id=? where id = ?", variant[0], app2[0]);
            exec(c, "update cp.applications set status='READY' where id = ?", app2[0]);
            exec(c, "update cp.applications set apply_link_opened_at = now() where id = ?", app2[0]);
            exec(c, "update cp.applications set status='SUBMITTED', submission_evidence='USER_REPORTED' where id = ?", app2[0]);
            eq("AWAITING_RESPONSE", one(c, "select outcome_stage from cp.applications where id = ?", app2[0]), "outcome");
            if (one(c, "select submitted_at from cp.applications where id = ?", app2[0]) == null) throw new AssertionError("submitted_at null");
        });
        ok("outcome moves independently of status and is logged", app, wsA, userA, c -> {
            exec(c, "update cp.applications set outcome_stage='SHORTLISTED' where id = ?", app2[0]);
            exec(c, "update cp.applications set outcome_stage='INTERVIEW' where id = ?", app2[0]);
            eq("SUBMITTED", one(c, "select status from cp.applications where id = ?", app2[0]), "status");
            eq(6L, count(c, "select count(*) from cp.application_events where application_id = ?", app2[0]), "events");
        });
        expectState("SUBMITTED is terminal for status (cannot cancel)", "CPS01", app, wsA, userA, c ->
                exec(c, "update cp.applications set status='CANCELLED' where id = ?", app2[0]));
        expectState("submission evidence cannot be rewritten after submission", "CPS01", app, wsA, userA, c ->
                exec(c, "update cp.applications set submission_evidence='API_CONFIRMED', submission_channel='AUTHORIZED_API' where id = ?", app2[0]));
        expectState("an outcome cannot be recorded before submission", "23514", app, wsA, userA, c -> {
            UUID x = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id) values (?, ?, ?) returning id", wsA, profA[0], job[2]));
            exec(c, "update cp.applications set outcome_stage='INTERVIEW' where id = ?", x);
        });
        expectState("API_CONFIRMED cannot be claimed from READY", "CPS01", app, wsA, userA, c -> {
            UUID x = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id, status, submission_channel) values (?, ?, ?, 'PREPARING', 'AUTHORIZED_API') returning id", wsA, profA[0], job[2]));
            exec(c, "update cp.applications set status='READY' where id = ?", x);
            exec(c, "update cp.applications set status='SUBMITTED', submission_evidence='API_CONFIRMED' where id = ?", x);
        });
        expectState("self-submit channel cannot enter SUBMISSION_QUEUED", "23514", app, wsA, userA, c -> {
            UUID x = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id, status) values (?, ?, ?, 'PREPARING') returning id", wsA, profA[0], job[2]));
            exec(c, "update cp.applications set status='READY' where id = ?", x);
            exec(c, "update cp.applications set status='SUBMISSION_QUEUED' where id = ?", x);
        });
        ok("events from a worker (no user context) are SYSTEM", app, wsA, null, c -> {
            UUID x = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id) values (?, ?, ?) returning id", wsA, profA[0], job[2]));
            eq("SYSTEM", one(c, "select actor_kind from cp.application_events where application_id = ?", x), "actor");
            exec(c, "update cp.applications set status='CANCELLED' where id = ?", x);
        });
        expectState("application events are append-only (no UPDATE)", "42501", app, wsA, userA, c ->
                exec(c, "update cp.application_events set to_status='X' where application_id = ?", app2[0]));
        expectState("application events are append-only (no DELETE)", "42501", app, wsA, userA, c ->
                exec(c, "delete from cp.application_events where application_id = ?", app2[0]));
        expectState("applications cannot be deleted by cp_app", "42501", app, wsA, userA, c ->
                exec(c, "delete from cp.applications where id = ?", app2[0]));
        expectState("an application's job cannot be changed", "42501", app, wsA, userA, c ->
                exec(c, "update cp.applications set job_id = ? where id = ?", job[1], app2[0]));
        ok("application_overview respects RLS (B sees none of A's)", app, wsB, userB, c -> {
            eq(0L, count(c, "select count(*) from cp.application_overview"), "B rows");
            if (count(su, "select count(*) from cp.applications where workspace_id = ?", wsA) == 0) throw new AssertionError("A has no rows");
        });
        UUID[] stale = new UUID[1];
        ok("self-reported application for an older submission", app, wsA, userA, c ->
                stale[0] = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id, status, submission_evidence) values (?, ?, ?, 'SUBMITTED', 'USER_REPORTED') returning id", wsA, profA[0], job[1])));
        exec(su, "update cp.applications set outcome_updated_at = now() - interval '31 days' where id = ?", stale[0]);
        ok("NO_RESPONSE is derived after 30 days awaiting (stored stage unchanged)", app, wsA, userA, c -> {
            eq("NO_RESPONSE", one(c, "select outcome_display from cp.application_overview where id = ?", stale[0]), "display");
            eq("AWAITING_RESPONSE", one(c, "select outcome_stage from cp.application_overview where id = ?", stale[0]), "stored");
        });

        // -------------------------------------- 9. attempts and idempotency keys
        UUID[] apiApp = new UUID[1], att1 = new UUID[1];
        String attempt = "insert into cp.application_attempts (workspace_id, application_id, attempt_no, integration_id, quota_date) values (?, ?, ?, ?, ?) returning id";
        String toQueue = "update cp.applications set status='SUBMISSION_QUEUED' where id = ?";
        ok("with nothing in place the preflight lists every missing gate", app, wsA, null, c -> {
            apiApp[0] = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id, status, submission_channel) values (?, ?, ?, 'PREPARING', 'AUTHORIZED_API') returning id", wsA, profA[0], job[2]));
            exec(c, "update cp.applications set status='READY' where id = ?", apiApp[0]);
            eq("NOT_ELIGIBLE,RESUME_NOT_VERIFIED,CONSENT_MISSING,AUTOMATION_OFF", blockers(c, apiApp[0]), "blockers");
        });
        expectState("an application that fails a gate cannot be queued (CPS03)", "CPS03", app, wsA, null, c ->
                exec(c, toQueue, apiApp[0]));
        ok("match, verified resume, consent and policy clear the gates", app, wsA, userA, c -> {
            UUID m = uuid(one(c, """
                insert into cp.job_matches (workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                            score, category, eligibility, status)
                values (?, ?, ?, 1, 's1', 91, 'EXCELLENT', '{"eligible":true}', 'ELIGIBLE') returning id""", wsA, spA, job[2]));
            exec(c, "update cp.applications set match_id = ?, resume_variant_id = ? where id = ?", m, variant2[0], apiApp[0]);
            exec(c, "insert into cp.consents (workspace_id, user_id, consent_type, notice_version, granted) values (?, ?, 'API_SUBMISSION', 'n1', true)", wsA, userA);
            exec(c, "insert into cp.automation_policies (workspace_id, api_submission_enabled, daily_api_submission_limit) values (?, true, 50)", wsA);
            eq("", blockers(c, apiApp[0]), "blockers");
        });
        ok("answers: facts pass, AI suggestions and declarations need the candidate", app, wsA, userA, c -> {
            String q = "insert into cp.application_answers (workspace_id, application_id, question_key, question_text, category, is_required, answer_text, answer_source) values (?, ?, ?, 'Q', ?, ?, ?, ?)";
            exec(c, q, wsA, apiApp[0], "name", "CONTACT", true, "Asha", "PROFILE");
            exec(c, q, wsA, apiApp[0], "hobby", "OTHER", false, null, null);
            eq("", blockers(c, apiApp[0]), "profile fact + optional blank");
            for (Object[] r : new Object[][]{{"why", "OTHER", "Because", "AI_SUGGESTED"}, {"visa", "SPONSORSHIP", "No", "PROFILE"},
                                             {"legal", "LEGAL_DECLARATION", "Yes", "APPROVED_ANSWER"}, {"notice", "NOTICE_PERIOD", null, null}}) {
                exec(c, q, wsA, apiApp[0], r[0], r[1], true, r[2], r[3]);
                eq("ANSWERS_NEED_REVIEW", blockers(c, apiApp[0]), (String) r[0]);
                exec(c, "update cp.application_answers set answer_text = coalesce(answer_text, '30 days'), answer_source = 'USER_ENTERED', confirmed_by_user = true where application_id = ? and question_key = ?", apiApp[0], r[0]);
                eq("", blockers(c, apiApp[0]), r[0] + " confirmed");
            }
        });
        ok("an expired employer authorization blocks submission", app, wsA, userA, c -> {
            exec(c, "update cp.employer_integrations set expires_at = now() - interval '1 day' where id = ?", integration[0]);
            eq("SOURCE_NOT_AUTHORIZED", blockers(c, apiApp[0]), "expired");
            exec(c, "update cp.employer_integrations set expires_at = null where id = ?", integration[0]);
        });
        exec(su, "update cp.jobs set expires_at = now() - interval '1 minute' where id = ?", job[2]);
        ok("an expired listing blocks submission", app, wsA, null, c -> eq("JOB_CLOSED", blockers(c, apiApp[0]), "expired job"));
        exec(su, "update cp.jobs set expires_at = null where id = ?", job[2]);
        ok("the cleared application is queued", app, wsA, null, c -> eq(1, exec(c, toQueue, apiApp[0]), "queued"));
        expectState("consent withdrawn while queued stops the attempt", "CPS03", app, wsA, userA, c -> {
            exec(c, "insert into cp.consents (workspace_id, user_id, consent_type, notice_version, granted) values (?, ?, 'API_SUBMISSION', 'n1', false)", wsA, userA);
            one(c, attempt, wsA, apiApp[0], 1, integration[0], day);
        });
        expectState("another employer's integration cannot be used", "CPS03", app, wsA, null, c ->
                one(c, attempt, wsA, apiApp[0], 1, integration[1], day));
        expectState("API_CONFIRMED needs a successful attempt (CPS04)", "CPS04", app, wsA, null, c ->
                exec(c, "update cp.applications set status='SUBMITTED', submission_evidence='API_CONFIRMED' where id = ?", apiApp[0]));
        {
            // The attempt is written but not committed when the user presses cancel.
            String got = "";
            app.setAutoCommit(false);
            try {
                ctx(app, wsA, null);
                att1[0] = uuid(one(app, attempt, wsA, apiApp[0], 1, integration[0], day));
                Future<String> cancel = CompletableFuture.supplyAsync(() -> {
                    try {
                        tx(appB, wsA, userA, c -> exec(c, "update cp.applications set status='CANCELLED' where id = ?", apiApp[0]));
                        return "cancelled";
                    } catch (SQLException x) {
                        return x.getSQLState();
                    } catch (Exception x) {
                        return x.toString();
                    }
                });
                try { got = cancel.get(1, TimeUnit.SECONDS) + " before commit"; } catch (TimeoutException waiting) { /* blocked, as intended */ }
                app.commit();
                if (got.isEmpty()) got = cancel.get(10, TimeUnit.SECONDS);
            } catch (Exception x) {
                app.rollback();
                got = x.toString();
            }
            app.setAutoCommit(true);
            check("cancel racing a new attempt waits for it, then is refused (CPS04)", "CPS04".equals(got), got);
        }
        ok("the external key is application_id:attempt_no", app, wsA, null, c ->
                eq(apiApp[0] + ":1", one(c, "select external_idempotency_key from cp.application_attempts where id = ?", att1[0]), "external key"));
        expectState("no second attempt while one is IN_FLIGHT", "23505", app, wsA, null, c ->
                one(c, attempt, wsA, apiApp[0], 2, integration[0], day));
        ok("timeout -> attempt UNKNOWN", app, wsA, null, c ->
                exec(c, "update cp.application_attempts set status='UNKNOWN', finished_at=now() where id = ?", att1[0]));
        expectState("no second attempt while one is UNKNOWN", "23505", app, wsA, null, c ->
                one(c, attempt, wsA, apiApp[0], 2, integration[0], day));
        ok("application follows to SUBMISSION_UNKNOWN", app, wsA, null, c ->
                eq(1, exec(c, "update cp.applications set status='SUBMISSION_UNKNOWN' where id = ?", apiApp[0]), "updated"));
        expectState("no attempt at all from SUBMISSION_UNKNOWN", "CPS03", app, wsA, null, c ->
                one(c, attempt, wsA, apiApp[0], 2, integration[0], day));
        expectState("SUBMISSION_UNKNOWN cannot be called FAILED before reconciliation", "CPS04", app, wsA, null, c ->
                exec(c, "update cp.applications set status='FAILED' where id = ?", apiApp[0]));
        ok("reconciled as not received -> corrected resubmission gets attempt 2 and a new key", app, wsA, null, c -> {
            exec(c, "update cp.application_attempts set status='RECONCILED_FAILED' where id = ?", att1[0]);
            exec(c, "update cp.applications set status='FAILED' where id = ?", apiApp[0]);
            exec(c, "update cp.applications set status='READY' where id = ?", apiApp[0]);
            exec(c, toQueue, apiApp[0]);
            UUID att2 = uuid(one(c, attempt, wsA, apiApp[0], 2, integration[0], day));
            eq(apiApp[0] + ":2", one(c, "select external_idempotency_key from cp.application_attempts where id = ?", att2), "key");
            exec(c, "update cp.application_attempts set status='SUCCEEDED', http_status=200, finished_at=now() where id = ?", att2);
            exec(c, "update cp.applications set status='SUBMITTED', submission_evidence='API_CONFIRMED' where id = ?", apiApp[0]);
        });
        ok("a worker can suspend a failing integration, which blocks its applications", app, wsA, null, c -> {
            eq(true, one(c, "select cp.suspend_integration(?, 'HTTP 401')", integration[1]), "suspended");
            eq(false, one(c, "select cp.suspend_integration(?, 'HTTP 401')", integration[1]), "already suspended");
            eq("HTTP 401", one(c, "select suspended_reason from cp.employer_integrations where id = ?", integration[1]), "reason");
        });
        ok("a worker cannot re-activate it (0 rows)", app, wsA, null, c ->
                eq(0, exec(c, "update cp.employer_integrations set status = 'ACTIVE' where id = ?", integration[1]), "updated"));
        expectState("deleting the profile cannot erase application history", "23503", app, wsA, userA, c ->
                exec(c, "delete from cp.candidate_profiles where id = ?", profA[0]));
        ok("a profile without applications can be deleted", app, idE[1], idE[0], c -> {
            UUID x = uuid(one(c, "insert into cp.candidate_profiles (workspace_id, full_name) values (?, 'Esha') returning id", idE[1]));
            exec(c, "insert into cp.candidate_profile_versions (workspace_id, profile_id, profile_version, snapshot) values (?, ?, 1, '{}')", idE[1], x);
            eq(1, exec(c, "delete from cp.candidate_profiles where id = ?", x), "deleted");
        });
        ok("profile versions are stored", app, wsA, userA, c ->
                exec(c, "insert into cp.candidate_profile_versions (workspace_id, profile_id, profile_version, snapshot, created_by) values (?, ?, 1, '{\"fullName\":\"Asha\"}', ?)", wsA, profA[0], userA));
        expectState("profile versions are append-only", "42501", app, wsA, userA, c ->
                exec(c, "update cp.candidate_profile_versions set snapshot = '{}'"));
        expectState("attempt quota_date cannot be rewritten", "42501", app, wsA, null, c ->
                exec(c, "update cp.application_attempts set quota_date = ? where id = ?", day.plusDays(1), att1[0]));

        // ------------------------------------------------------- 10. quota
        {
            int threads = 8, perThread = 10;
            AtomicInteger granted = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> fs = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                fs.add(pool.submit(() -> {
                    try (Connection c = connect("cp_app")) {
                        go.await();
                        for (int i = 0; i < perThread; i++) {
                            tx(c, wsA, null, cc -> {
                                if (Boolean.TRUE.equals(one(cc, "select cp.reserve_api_submission(?)", day))) granted.incrementAndGet();
                            });
                        }
                    }
                    return null;
                }));
            }
            go.countDown();
            String err = "";
            for (Future<?> f : fs) {
                try { f.get(); } catch (Exception e) { err = e.toString(); }
            }
            pool.shutdown();
            long reserved = count(su, "select api_submissions_reserved from cp.usage_counters where workspace_id = ? and usage_date = ?", wsA, day);
            check("80 concurrent reservations against a limit of 50 grant exactly 50",
                    err.isEmpty() && granted.get() == 50 && reserved == 50, "granted=" + granted + " reserved=" + reserved + " " + err);
        }
        ok("at the limit, reserve returns false", app, wsA, null, c ->
                eq(false, one(c, "select cp.reserve_api_submission(?)", day), "reserve"));
        ok("CONFIRMED moves a slot from reserved to confirmed and keeps it used", app, wsA, null, c -> {
            one(c, "select cp.settle_api_submission(?, 'CONFIRMED')", day);
            eq(49L, count(c, "select api_submissions_reserved from cp.usage_counters where usage_date = ?", day), "reserved");
            eq(1L, count(c, "select api_submissions_confirmed from cp.usage_counters where usage_date = ?", day), "confirmed");
            eq(false, one(c, "select cp.reserve_api_submission(?)", day), "reserve");
        });
        ok("RELEASED frees a slot for a new reservation", app, wsA, null, c -> {
            one(c, "select cp.settle_api_submission(?, 'RELEASED')", day);
            eq(true, one(c, "select cp.reserve_api_submission(?)", day), "reserve");
        });
        expectState("settling with nothing reserved raises CPQ02", "CPQ02", app, wsA, null, c ->
                one(c, "select cp.settle_api_submission(?, 'CONFIRMED')", day.plusDays(5)));
        expectState("platform ceiling of 50 holds even for a direct write", "23514", su, null, null, c ->
                exec(c, "update cp.usage_counters set api_submissions_confirmed = 51 where workspace_id = ? and usage_date = ?", wsA, day));
        ok("no automation policy row = no API submissions (fail closed)", app, wsB, null, c ->
                eq(false, one(c, "select cp.reserve_api_submission(?)", day), "reserve"));
        ok("FREE plan caps API submissions at 5 even if the user asks for 50", app, wsB, userB, c -> {
            exec(c, "insert into cp.automation_policies (workspace_id, api_submission_enabled, daily_api_submission_limit) values (?, true, 50)", wsB);
            int n = 0;
            for (int i = 0; i < 8; i++) if (Boolean.TRUE.equals(one(c, "select cp.reserve_api_submission(?)", day))) n++;
            eq(5, n, "granted");
        });
        ok("paused automation reserves nothing", app, wsB, userB, c -> {
            exec(c, "update cp.automation_policies set paused = true where workspace_id = ?", wsB);
            eq(false, one(c, "select cp.reserve_api_submission(?)", day.plusDays(1)), "reserve");
        });
        ok("kit counter respects the FREE entitlement (5)", app, wsB, userB, c -> {
            int n = 0;
            for (int i = 0; i < 7; i++) if (Boolean.TRUE.equals(one(c, "select cp.try_increment_usage(?, 'kits_prepared')", day))) n++;
            eq(5, n, "kits");
            eq(true, one(c, "select cp.try_increment_usage(?, 'self_submissions_reported')", day), "self-report uncapped");
        });
        expectState("unknown usage counters are rejected", "22023", app, wsB, userB, c ->
                one(c, "select cp.try_increment_usage(?, 'api_submissions_confirmed')", day));
        expectState("reserve without tenant context raises", "42501", app, null, null, c ->
                one(c, "select cp.reserve_api_submission(?)", day));

        // ------------------------------------------------------ 11. task queue
        expectState("cp_app cannot enqueue a task for another workspace", "42501", app, wsA, null, c ->
                exec(c, "insert into cp.task_queue (queue, workspace_id) values ('tenant.match', ?)", wsB));
        expectState("tenant tasks require a workspace", "23514", sys, null, null, c ->
                exec(c, "insert into cp.task_queue (queue) values ('tenant.match')"));
        ok("dedupe: an identical pending task is skipped, not duplicated", app, wsA, null, c -> {
            String ins = """
                insert into cp.task_queue (queue, workspace_id, dedupe_key, payload) values ('tenant.match', ?, 'match:a:1', '{"jobId":1}')
                on conflict (queue, dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING') do nothing""";
            eq(1, exec(c, ins, wsA), "first");
            eq(0, exec(c, ins, wsA), "second");
        });
        ok("cp_system can use the same dedupe clause for scheduled discovery", sys, null, null, c -> {
            String ins = """
                insert into cp.task_queue (queue, dedupe_key) values ('system.nightly', 'board:1')
                on conflict (queue, dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING') do nothing""";
            eq(1, exec(c, ins), "first");
            eq(0, exec(c, ins), "second");
        });
        expectState("cp_system cannot read a task's payload", "42501", sys, null, null, c ->
                count(c, "select count(payload) from cp.task_queue"));
        expectState("cp_system cannot read a task's workspace", "42501", sys, null, null, c ->
                count(c, "select count(workspace_id) from cp.task_queue"));
        ok("cp_system can enqueue a matching sweep for a workspace without duplicating it", sys, null, null, c -> {
            String ins = """
                insert into cp.task_queue (queue, workspace_id, dedupe_key) values ('tenant.sweep', ?, 'sweep:1')
                on conflict (queue, dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING') do nothing""";
            eq(1, exec(c, ins, wsB), "first");
            eq(0, exec(c, ins, wsB), "second");
        });
        ok("cp_system can enqueue system and tenant tasks", sys, null, null, c -> {
            exec(c, "insert into cp.task_queue (queue, payload) values ('system.discovery', '{\"boardId\":1}')");
            exec(c, "insert into cp.task_queue (queue, workspace_id) values ('tenant.match', ?)", wsB);
        });
        {
            Object[] claimed = new Object[1];
            String detail = "";
            boolean okClaim = false;
            try {
                app.setAutoCommit(false);
                appB.setAutoCommit(false);
                List<Object[]> r1 = rows(app, "select id, workspace_id from cp.claim_tasks('tenant.match', 'w1', 10)");
                List<Object[]> r2 = rows(appB, "select id from cp.claim_tasks('tenant.match', 'w2', 10)");
                app.commit();
                appB.commit();
                claimed[0] = r1.isEmpty() ? null : r1.get(0)[0];
                okClaim = r1.size() == 2 && r2.isEmpty();
                detail = "w1=" + r1.size() + " w2=" + r2.size();
            } catch (Exception e) {
                app.rollback(); appB.rollback();
                detail = e.toString();
            }
            check("SKIP LOCKED: a second worker does not receive tasks the first is claiming", okClaim, detail);
            List<Object[]> again = rows(appB, "select id from cp.claim_tasks('tenant.match', 'w2', 10)");
            appB.commit();
            check("RUNNING tasks with a live lease are not re-claimed", again.isEmpty(), "got " + again.size());
            boolean done = Boolean.TRUE.equals(one(app, "select cp.complete_task(?, 'w1')", claimed[0]));
            boolean doneTwice = Boolean.TRUE.equals(one(app, "select cp.complete_task(?, 'w1')", claimed[0]));
            app.commit();
            check("complete_task succeeds once for the lease holder", done && !doneTwice, "first=" + done + " second=" + doneTwice);
            app.setAutoCommit(true);
            appB.setAutoCommit(true);
        }
        ok("fail_task retries while attempts remain; defer_task does not spend an attempt", app, wsA, null, c -> {
            Object id = one(c, "insert into cp.task_queue (queue, workspace_id, max_attempts) values ('tenant.submit', ?, 2) returning id", wsA);
            eq(id, one(c, "select id from cp.claim_tasks('tenant.submit', 'w1', 1)"), "claim 1");
            eq("READY", one(c, "select cp.fail_task(?, 'w1', 'HTTP 500', interval '0 seconds')", id), "after fail 1");
            eq(id, one(c, "select id from cp.claim_tasks('tenant.submit', 'w1', 1)"), "claim 2");
            eq(true, one(c, "select cp.defer_task(?, 'w1', now())", id), "defer");
            eq(1L, count(c, "select attempts from cp.task_queue where id = ?", id), "attempts after defer");
            eq(id, one(c, "select id from cp.claim_tasks('tenant.submit', 'w1', 1)"), "claim 3");
            eq("DEAD", one(c, "select cp.fail_task(?, 'w1', 'HTTP 500', interval '0 seconds')", id), "after final fail");
        });
        expectState("cp_system cannot claim tenant queues", "42501", sys, null, null, c ->
                rows(c, "select * from cp.claim_tasks('tenant.match', 'x', 1)"));
        expectState("cp_app cannot claim system queues", "42501", app, null, null, c ->
                rows(c, "select * from cp.claim_tasks('system.discovery', 'x', 1)"));
        ok("cp_system claims system queues", sys, null, null, c ->
                eq(1, rows(c, "select * from cp.claim_tasks('system.discovery', 's1', 5)").size(), "claimed"));
        String fetch = """
            insert into cp.task_queue (queue, workspace_id, dedupe_key) values ('system.discovery', ?, ?)
            on conflict (queue, dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING') do nothing""";
        ok("the scheduler enqueues a board fetch", sys, null, null, c -> eq(1, exec(c, fetch, null, "board:1"), "inserted"));
        ok("an admin's fetch request skips a board already queued and adds a new one", app, wsA, userA, c -> {
            eq(0, exec(c, fetch, wsA, "board:1"), "already queued by the scheduler");
            eq(1, exec(c, fetch, wsA, "board:2"), "new");
        });
        ok("cp_system claims the admin's request too", sys, null, null, c ->
                eq(2, rows(c, "select * from cp.claim_tasks('system.discovery', 's1', 5)").size(), "claimed"));

        exec(su, "insert into cp.task_queue (queue, status, updated_at) values ('system.old', 'DONE', now() - interval '40 days'), ('system.old', 'DEAD', now() - interval '3 days')");
        exec(su, "insert into cp.inbound_webhooks (provider, event_id, event_type, status, received_at) values ('CLERK', 'old', 'x', 'PROCESSED', now() - interval '40 days'), ('CLERK', 'stuck', 'x', 'RECEIVED', now() - interval '40 days')");
        ok("pruning removes only old, finished operational rows", app, null, null, c ->
                eq(2L, count(c, "select cp.prune_operations()"), "removed"));
        expectState("pruning cannot be set below 7 days", "22023", app, null, null, c ->
                one(c, "select cp.prune_operations(interval '1 day')"));

        // --------------------------------------------------- 12. account deletion
        ok("mark_user_deleted is idempotent and blocks re-provisioning", app, null, null, c -> {
            UUID ws = uuid(one(c, "select workspace_id from cp.bootstrap_identity('user_D','d@example.test')"));
            eq(ws, one(c, "select * from cp.mark_user_deleted('user_D')"), "first call");
            eq(0L, count(c, "select count(*) from cp.mark_user_deleted('user_D')"), "second call");
            List<Object[]> r = rows(c, "select workspace_id, user_status from cp.bootstrap_identity('user_D','d@example.test')");
            eq(null, r.get(0)[0], "workspace after delete");
            eq("DELETED", r.get(0)[1], "status");
        });
        expectState("an ACTIVE workspace cannot be purged", "55000", app, wsB, userB, c ->
                one(c, "select cp.purge_workspace(?)", wsB));
        expectState("a workspace can only be purged from its own context", "42501", app, wsB, userB, c ->
                one(c, "select cp.purge_workspace(?)", wsA));
        ok("account deletion as cp_app: mark, enqueue, purge; a retry is harmless", app, null, null, c -> {
            eq(wsA, one(c, "select * from cp.mark_user_deleted('user_A')"), "marked");
            ctx(c, wsA, null);
            exec(c, "insert into cp.task_queue (queue, workspace_id) values ('tenant.delete_workspace', ?)", wsA);
            eq(true, one(c, "select cp.purge_workspace(?)", wsA), "first purge");
            eq(false, one(c, "select cp.purge_workspace(?)", wsA), "second purge");
        });
        {
            StringBuilder left = new StringBuilder();
            int tables = 0;
            for (Object[] r : rows(su, """
                    select table_name::text, column_name::text from information_schema.columns
                     where table_schema = 'cp' and column_name in ('workspace_id', 'owner_workspace_id')
                       and table_name not in ('application_overview', 'recommended_jobs')""")) {
                tables++;
                long n = count(su, "select count(*) from cp." + r[0] + " where " + r[1] + " = ?", wsA);
                if (n != 0) left.append(r[0]).append('=').append(n).append(' ');
            }
            check("after the purge no table holds a row of the workspace (" + tables + " tables)", left.isEmpty() && tables > 30, left.toString());
        }
        ok("the purge keeps shared jobs and other tenants", su, null, null, c -> {
            eq(3L, count(c, "select count(*) from cp.jobs where owner_workspace_id is null"), "shared jobs");
            eq(1L, count(c, "select count(*) from cp.candidate_profiles where workspace_id = ?", wsB), "B's profile");
        });
        ok("the deleted user's email is erased and a late request cannot restore it", app, null, null, c -> {
            eq("erased@invalid", one(su, "select email from cp.users where id = ?", userA), "email");
            one(c, "select user_status from cp.bootstrap_identity('user_A','a@example.test')");
            c.commit();
            eq("erased@invalid", one(su, "select email from cp.users where id = ?", userA), "email after late request");
        });
        ok("deleting a workspace cascades through FORCE-RLS tenant tables", su, null, null, c -> {
            UUID ws = uuid(one(c, "select workspace_id from cp.lookup_identity('user_C')"));
            exec(c, "insert into cp.candidate_profiles (workspace_id, full_name) values (?, 'Chitra')", ws);
            eq(1, exec(c, "delete from cp.workspaces where id = ?", ws), "deleted");
            eq(0L, count(c, "select count(*) from cp.candidate_profiles where workspace_id = ?", ws), "profiles left");
        });

        // ------------------------------------------- 13. recommendations from the profile
        UUID wsR = uuid(one(app, "select workspace_id from cp.bootstrap_identity('user_R','r@example.test')"));
        Map<String, UUID> jobR = new LinkedHashMap<>();
        ok("set-up: shared jobs for the recommendation tests", sys, null, null, c -> {
            for (String t : List.of("Best", "Good", "Weak", "Barred", "Closed", "Expired", "Repost", "Scam", "Disliked"))
                jobR.put(t, uuid(one(c, "insert into cp.jobs (source_id, external_job_id, company_name, title, application_url) values (?, ?, 'Initech', ?, 'https://example.test/r') returning id", ghSource, "rec-" + t, t)));
            exec(c, "update cp.jobs set is_active = false where id = ?", jobR.get("Closed"));
            exec(c, "update cp.jobs set expires_at = now() - interval '1 hour' where id = ?", jobR.get("Expired"));
            exec(c, "update cp.jobs set duplicate_of_job_id = ? where id = ?", jobR.get("Best"), jobR.get("Repost"));
            exec(c, "update cp.jobs set fraud_signals = '[\"ASKS_FOR_PAYMENT\"]' where id = ?", jobR.get("Scam"));
        });
        {
            int threads = 6;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                fs.add(pool.submit(() -> {
                    try (Connection c = connect("cp_app")) {
                        int[] n = new int[1];
                        go.await();
                        tx(c, wsR, null, x -> n[0] = confirmProfile(x, wsR));
                        return n[0];
                    }
                }));
            }
            go.countDown();
            int created = 0;
            String err = "";
            for (Future<Integer> f : fs) {
                try { created += f.get(); } catch (Exception e) { err = e.toString(); }
            }
            pool.shutdown();
            check("6 simultaneous confirmations on the FREE plan create exactly one search and no error",
                    err.isEmpty() && created == 1, "created=" + created + " " + err);
        }
        UUID spR = uuid(one(su, "select id from cp.search_profiles where workspace_id = ?", wsR));
        ok("confirming queues a matching run that the API can see", app, wsR, null, c -> {
            long queued = count(c, "select count(*) from cp.task_queue where queue = 'tenant.match' and status = 'READY'");
            if (queued < 1) throw new AssertionError("no task queued");
            eq("", recommended(c), "list before scoring");
        });
        ok("only open, trusted, eligible jobs above the threshold are recommended, best first", app, wsR, null, c -> {
            for (String t : jobR.keySet()) score(c, wsR, spR, jobR.get(t), 80);
            score(c, wsR, spR, jobR.get("Best"), 92);
            score(c, wsR, spR, jobR.get("Good"), 70);
            score(c, wsR, spR, jobR.get("Weak"), 69);
            score(c, wsR, spR, jobR.get("Barred"), null);
            eq("Best,Disliked,Good", recommended(c), "list");
        });
        ok("a dismissed job stays away and a saved job stays saved after re-scoring", app, wsR, null, c -> {
            exec(c, "update cp.job_matches set status = 'DISMISSED' where job_id = ?", jobR.get("Disliked"));
            exec(c, "update cp.job_matches set status = 'SAVED' where job_id = ?", jobR.get("Good"));
            score(c, wsR, spR, jobR.get("Disliked"), 99);
            score(c, wsR, spR, jobR.get("Good"), 75);
            eq("Best,Good", recommended(c), "list");
            eq("Good", one(c, "select string_agg(title, ',') from cp.recommended_jobs where is_saved"), "saved");
        });
        ok("a saved job that becomes ineligible leaves the list", app, wsR, null, c -> {
            score(c, wsR, spR, jobR.get("Good"), null);
            eq("Best", recommended(c), "list");
            score(c, wsR, spR, jobR.get("Good"), 75);
            eq("Best,Good", recommended(c), "list after it is eligible again");
        });
        ok("applying removes a job from the list; cancelling brings it back", app, wsR, null, c -> {
            UUID x = uuid(one(c, "insert into cp.applications (workspace_id, profile_id, job_id) select ?, id, ? from cp.candidate_profiles returning id", wsR, jobR.get("Best")));
            eq("Good", recommended(c), "after applying");
            exec(c, "update cp.applications set status = 'CANCELLED' where id = ?", x);
            eq("Best,Good", recommended(c), "after cancelling");
        });
        ok("a profile change marks old scores as outdated until they are scored again", app, wsR, null, c -> {
            eq(0L, count(c, "select count(*) from cp.recommended_jobs where is_outdated"), "before");
            eq(0, confirmProfile(c, wsR), "searches created by a second confirmation");
            eq(2L, count(c, "select count(*) from cp.recommended_jobs where is_outdated"), "after the change");
            score(c, wsR, spR, jobR.get("Best"), 93);
            eq(1L, count(c, "select count(*) from cp.recommended_jobs where is_outdated"), "after one new score");
        });
        ok("an unconfirmed profile gets no recommendations", app, wsR, null, c -> {
            exec(c, "update cp.candidate_profiles set confirmed_at = null");
            eq("", recommended(c), "list");
            exec(c, "update cp.candidate_profiles set confirmed_at = now()");
        });
        ok("another workspace sees none of these recommendations", app, wsB, userB, c ->
                eq(0L, count(c, "select count(*) from cp.recommended_jobs where workspace_id = ?", wsR), "visible"));
        expectState("the discovery worker cannot read recommendations", "42501", sys, null, null, c ->
                count(c, "select count(*) from cp.recommended_jobs"));
        exec(su, "update cp.workspaces set plan_code = 'PRO' where id = ?", wsR);
        ok("two searches finding the same job list it once, with the better score", app, wsR, null, c -> {
            UUID own = uuid(one(c, "insert into cp.search_profiles (workspace_id, profile_id, name, role_categories) select ?, id, 'My search', '{SOFTWARE_ENGINEERING}' from cp.candidate_profiles returning id", wsR));
            score(c, wsR, own, jobR.get("Best"), 96);
            score(c, wsR, own, jobR.get("Disliked"), 95);
            eq("Best,Good", recommended(c), "list; a job dismissed in one search stays away in the other");
            eq(1L, count(c, "select count(*) from cp.recommended_jobs where title = 'Best' and score = 96"), "better score");
        });
        expectState("a workspace cannot have two searches made from the profile", "23505", app, wsR, null, c ->
                exec(c, "insert into cp.search_profiles (workspace_id, profile_id, name, origin, role_categories) select ?, id, 'Again', 'PROFILE', '{JAVA_BACKEND}' from cp.candidate_profiles", wsR));
        ok("an archived search recommends nothing and is not created again", app, wsR, null, c -> {
            exec(c, "update cp.search_profiles set archived_at = now()");
            eq("", recommended(c), "list");
            eq(0, confirmProfile(c, wsR), "searches created");
        });

        app.close();
        appB.close();
        sys.close();
    }
}
