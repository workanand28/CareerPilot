package com.careerpilot.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.careerpilot.BackendTest;
import com.careerpilot.identity.CurrentUser;
import com.careerpilot.identity.IdentityService;
import com.careerpilot.identity.TenantTransaction;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One user cannot read or change the data of another, and without a user nobody sees any data. The tests use the
 * application's own connections (cp_app) and {@link TenantTransaction}, like every service.
 *
 * <p>Two users, Anna and Ben, get rows in every table and view with user data. A new table makes
 * {@link #everyTableWithUserDataIsTested()} fail until {@link #SEED} gives it rows too.
 */
@BackendTest
class IsolationTests {

    /** Tables that the application can read, and that hold nobody's personal data. */
    private static final Map<String, String> SHARED = Map.of(
            "plans", "the plans on sale",
            "plan_entitlements", "what each plan allows",
            "job_sources", "the job boards we read",
            "companies", "employers, from public job listings",
            "company_boards", "the job boards of each employer",
            "employer_integrations", "employers that allow submission through their API",
            "job_ingestion_runs", "the record of each job download",
            "shedlock", "which server runs a scheduled job",
            "inbound_webhooks", "message ids from Clerk, Resend and billing, so a repeat is harmless",
            "admin_audit_logs", "what platform admins did. Only they can read it");

    /**
     * One row in every table with user data, written by the server's administrator without the triggers: this test
     * is about who sees a row, and the schema tests check the business rules. Each $name becomes a quoted value.
     */
    private static final String SEED = """
            SET LOCAL session_replication_role = replica;

            INSERT INTO cp.company_boards (id, source_id, board_token, status)
            SELECT $board::uuid, id, $tag, 'ACTIVE' FROM cp.job_sources WHERE code = 'GREENHOUSE';
            INSERT INTO cp.employer_integrations (id, board_id, secret_reference, agreement_reference)
            VALUES ($integration, $board, 'sm://test', 'agreement');

            INSERT INTO cp.subscriptions (workspace_id, plan_code, provider, provider_subscription_id, status, last_event_at)
            VALUES ($workspace, 'FREE', 'TESTPAY', $tag, 'ACTIVE', now());
            INSERT INTO cp.consents (workspace_id, user_id, consent_type, notice_version, granted)
            VALUES ($workspace, $user, 'PRIVACY_NOTICE', 'v1', true);
            INSERT INTO cp.automation_policies (workspace_id) VALUES ($workspace);
            INSERT INTO cp.usage_counters (workspace_id, usage_date) VALUES ($workspace, current_date);
            INSERT INTO cp.idempotency_keys (workspace_id, idempotency_key, request_method, request_path, request_hash)
            VALUES ($workspace, $tag, 'POST', '/api/v1/applications', repeat('0', 64));
            INSERT INTO cp.daily_reports (workspace_id, report_date, metrics) VALUES ($workspace, current_date, '{}');
            INSERT INTO cp.notification_logs (workspace_id, event_type, dedupe_key) VALUES ($workspace, 'DAILY_REPORT', $tag);
            INSERT INTO cp.audit_logs (workspace_id, actor_user_id, action, target_type)
            VALUES ($workspace, $user, 'TEST', 'workspaces');
            INSERT INTO cp.ai_task_runs (workspace_id, task_type, model_id, prompt_version, status)
            VALUES ($workspace, 'RESUME_PARSE', 'test-model', 'v1', 'SUCCEEDED');

            INSERT INTO cp.candidate_profiles (id, workspace_id, full_name, confirmed_at)
            VALUES ($profile, $workspace, $name, now());
            INSERT INTO cp.candidate_profile_versions (workspace_id, profile_id, profile_version, snapshot, created_by)
            VALUES ($workspace, $profile, 1, '{}', $user);
            INSERT INTO cp.candidate_skills (workspace_id, profile_id, skill_name) VALUES ($workspace, $profile, 'Java');
            INSERT INTO cp.candidate_experiences (workspace_id, profile_id, employer, title, employment_type)
            VALUES ($workspace, $profile, 'Example Ltd', 'Developer', 'FULL_TIME');
            INSERT INTO cp.candidate_projects (workspace_id, profile_id, project_name)
            VALUES ($workspace, $profile, 'Library app');
            INSERT INTO cp.candidate_education (workspace_id, profile_id, institution)
            VALUES ($workspace, $profile, 'Example College');
            INSERT INTO cp.candidate_certifications (workspace_id, profile_id, name)
            VALUES ($workspace, $profile, 'Java certificate');
            INSERT INTO cp.approved_answers (workspace_id, profile_id, question_type, answer_text, approved_by)
            VALUES ($workspace, $profile, 'NOTICE_PERIOD', '30 days', $user);

            INSERT INTO cp.resume_documents (id, workspace_id, original_filename, storage_key, mime_type, size_bytes, file_sha256)
            VALUES ($resume, $workspace, 'resume.pdf', $tag, 'application/pdf', 1000, repeat('0', 64));
            INSERT INTO cp.resume_parses (workspace_id, resume_id, parser_version) VALUES ($workspace, $resume, 'v1');
            INSERT INTO cp.search_profiles (id, workspace_id, profile_id, name, role_categories)
            VALUES ($search, $workspace, $profile, 'Java jobs', '{JAVA_BACKEND}');

            -- Two private jobs: one with an application, and one that the view recommended_jobs shows.
            INSERT INTO cp.jobs (id, source_id, board_id, owner_workspace_id, external_job_id, company_name, title,
                                 application_url)
            SELECT x.id, s.id, $board, $workspace, x.id::text, 'Example Ltd', x.title, 'https://jobs.example/' || x.id
              FROM cp.job_sources s, (VALUES ($job::uuid, 'Java developer'), ($recommendedJob::uuid, 'Backend developer')) x (id, title)
             WHERE s.code = 'MANUAL';
            INSERT INTO cp.resume_variants (id, workspace_id, profile_id, job_id, source_resume_id, template_code,
                                            content_json, prompt_version, model_id)
            VALUES ($variant, $workspace, $profile, $job, $resume, 'ATS_CLASSIC', '{}', 'v1', 'test-model');
            INSERT INTO cp.variant_claims (workspace_id, variant_id, claim_key, claim_text, verification_status)
            VALUES ($workspace, $variant, 'skill.java', 'Java', 'NEEDS_REVIEW');
            INSERT INTO cp.ats_analyses (workspace_id, variant_id, job_id, readiness_score, analyzer_version)
            VALUES ($workspace, $variant, $job, 80, 'v1');
            INSERT INTO cp.cover_letters (workspace_id, profile_id, job_id, content_text, prompt_version, model_id)
            VALUES ($workspace, $profile, $job, 'Dear hiring team', 'v1', 'test-model');
            INSERT INTO cp.job_imports (workspace_id, input_kind, status, job_id)
            VALUES ($workspace, 'PASTED_TEXT', 'RESOLVED', $job);
            INSERT INTO cp.job_matches (id, workspace_id, search_profile_id, job_id, profile_version, scoring_version,
                                        score, eligibility, status)
            VALUES ($match, $workspace, $search, $job, 1, 'v1', 90, '{}', 'ELIGIBLE'),
                   ($recommendedMatch, $workspace, $search, $recommendedJob, 1, 'v1', 85, '{}', 'ELIGIBLE');
            INSERT INTO cp.match_feedback (workspace_id, match_id, reason) VALUES ($workspace, $match, 'RELEVANT');

            INSERT INTO cp.applications (id, workspace_id, profile_id, job_id, match_id, resume_variant_id)
            VALUES ($application, $workspace, $profile, $job, $match, $variant);
            INSERT INTO cp.application_answers (workspace_id, application_id, question_key, question_text, category)
            VALUES ($workspace, $application, 'notice', 'Notice period?', 'NOTICE_PERIOD');
            INSERT INTO cp.application_attempts (workspace_id, application_id, attempt_no, integration_id, quota_date)
            VALUES ($workspace, $application, 1, $integration, current_date);
            INSERT INTO cp.application_events (workspace_id, application_id, actor_user_id, actor_kind)
            VALUES ($workspace, $application, $user, 'USER');
            INSERT INTO cp.interview_briefs (workspace_id, application_id, content, prompt_version, model_id)
            VALUES ($workspace, $application, '{}', 'v1', 'test-model');
            INSERT INTO cp.task_queue (queue, workspace_id) VALUES ('tenant.match', $workspace);
            """;

    /**
     * Before the rules on rows, the trigger of this table looks for the application, which Ben cannot see. So the
     * trigger refuses first ("submission blocked").
     */
    private static final Map<String, String> REFUSED_BY_A_TRIGGER = Map.of("application_attempts", "CPS03");

    private static final String NOT_ALLOWED = "42501";

    private static TestUsers users;

    @Autowired
    private JdbcClient database;

    @Autowired
    private TenantTransaction tenant;

    @Autowired
    private IdentityService identities;

    @Autowired
    private TransactionTemplate ordinaryTransaction;

    /** Guards the other tests: they cover a table only if both users have rows in it. */
    @Test
    void everyTableWithUserDataIsTested() throws SQLException {
        List<Relation> relations = relations();
        assertThat(relations).extracting(Relation::name)
                .contains("users", "workspaces", "candidate_profiles", "jobs", "applications", "recommended_jobs");
        assertThat(relations).filteredOn(relation -> relation.owner() == null).extracting(Relation::name)
                .as("Tables that the application can read, without workspace_id. A new table with user data needs "
                        + "workspace_id. Any other new table needs a line in SHARED")
                .containsExactlyInAnyOrderElementsOf(SHARED.keySet());

        List<String> missing = new ArrayList<>();
        for (Relation relation : userData()) {
            for (CurrentUser user : List.of(anna(), ben())) {
                if (asAdmin("SELECT count(*) FROM " + relation + " WHERE " + relation.owner() + " = ?",
                        relation.ownerOf(user)) == 0) {
                    missing.add(relation + " has no row of " + users().nameOf(user));
                }
            }
        }
        assertThat(missing).as("Add rows for these tables to SEED").isEmpty();
    }

    @TestFactory
    Stream<DynamicTest> userBCannotReadTheDataOfUserA() throws SQLException {
        return userData().stream().map(relation -> dynamicTest(relation.toString(), () -> {
            String rowsOf = "SELECT count(*) FROM " + relation + " WHERE " + relation.owner() + " = ?";
            String rowsOfOthers = "SELECT count(*) FROM " + relation + " WHERE " + relation.owner() + " <> ?";

            assertThat(as(ben(), () -> count(rowsOf, relation.ownerOf(anna()))))
                    .as("%s: Anna's rows that Ben sees", relation).isZero();
            assertThat(as(ben(), () -> count(rowsOfOthers, relation.ownerOf(ben()))))
                    .as("%s: rows of others that Ben sees", relation).isZero();
            // Otherwise "Ben sees nothing" could only mean that the table cannot be read at all.
            assertThat(as(ben(), () -> count(rowsOf, relation.ownerOf(ben())))).as("%s: Ben's own rows", relation).isPositive();
            assertThat(as(anna(), () -> count(rowsOf, relation.ownerOf(anna())))).as("%s: Anna's own rows", relation).isPositive();
        }));
    }

    @TestFactory
    Stream<DynamicTest> userBCannotChangeTheDataOfUserA() throws SQLException {
        return tables().map(relation -> dynamicTest(relation.toString(), () -> {
            String annas = relation.owner() + " = '" + relation.ownerOf(anna()) + "'";
            String bens = relation.owner() + " = '" + relation.ownerOf(ben()) + "'";
            String column = updatableColumn(relation);
            String columns = insertableColumns(relation);
            String annasRow = asAdminText("SELECT to_jsonb(r) FROM " + relation + " r WHERE " + annas + " LIMIT 1");
            String before = fingerprint(relation, anna());

            assertThat(changedBy(ben(), "UPDATE " + relation + " SET " + column + " = " + column + " WHERE " + annas))
                    .as("%s: update Anna's rows", relation).isIn("0 rows", "refused " + NOT_ALLOWED);
            assertThat(changedBy(ben(), "DELETE FROM " + relation + " WHERE " + annas))
                    .as("%s: delete Anna's rows", relation).isIn("0 rows", "refused " + NOT_ALLOWED);
            assertThat(changedBy(ben(), "INSERT INTO " + relation + " (" + columns + ") SELECT " + columns
                    + " FROM jsonb_populate_record(NULL::" + relation + ", '" + annasRow.replace("'", "''") + "')"))
                    .as("%s: add a row to Anna's data", relation)
                    .isEqualTo("refused " + REFUSED_BY_A_TRIGGER.getOrDefault(relation.name(), NOT_ALLOWED));
            assertThat(changedBy(ben(), "UPDATE " + relation + " SET " + annas + " WHERE " + bens))
                    .as("%s: move Ben's own row to Anna", relation).isEqualTo("refused " + NOT_ALLOWED);

            assertThat(fingerprint(relation, anna())).as("%s: Anna's rows afterwards", relation).isEqualTo(before);
        }));
    }

    @TestFactory
    Stream<DynamicTest> withoutATenantContextNoRowsComeBack() throws SQLException {
        return userData().stream().map(relation -> dynamicTest(relation.toString(), () -> {
            String everyUsersRows = "SELECT count(*) FROM " + relation + " WHERE " + relation.owner() + " IS NOT NULL";
            assertThat(asAdmin(everyUsersRows)).as("%s: rows in the table", relation).isGreaterThanOrEqualTo(2);

            assertThat(count(everyUsersRows)).as("%s: rows outside a transaction", relation).isZero();
            Long inTransaction = ordinaryTransaction.execute(status -> count(everyUsersRows));
            assertThat(inTransaction).as("%s: rows in a transaction without the helper", relation).isZero();
        }));
    }

    @TestFactory
    Stream<DynamicTest> withoutATenantContextNothingChanges() throws SQLException {
        return tables().map(relation -> dynamicTest(relation.toString(), () -> {
            String column = updatableColumn(relation);
            assertThat(changedByNobody("UPDATE " + relation + " SET " + column + " = " + column))
                    .as("%s: update", relation).isIn("0 rows", "refused " + NOT_ALLOWED);
            assertThat(changedByNobody("DELETE FROM " + relation)).as("%s: delete", relation)
                    .isIn("0 rows", "refused " + NOT_ALLOWED);
        }));
    }

    /**
     * The pool lends the same connection to one request after another. The context must end with each transaction,
     * also when the work fails, or the next request would see the data of the user before.
     */
    @Test
    void aReusedConnectionDoesNotKeepTheLastUsersContext() {
        String profiles = "SELECT string_agg(full_name, ',' ORDER BY full_name) FROM cp.candidate_profiles";

        int connection = tenant.run(anna(), () -> {
            assertThat(database.sql(profiles).query(String.class).single()).isEqualTo("Anna");
            return backendPid();
        });
        assertNoContextOn(connection);

        int[] used = new int[1];
        assertThatThrownBy(() -> tenant.run(anna(), () -> {
            used[0] = backendPid();
            throw new IllegalStateException("the work failed");
        })).hasMessage("the work failed");
        assertNoContextOn(used[0]);

        assertThatThrownBy(() -> tenant.run(anna(), () -> {
            used[0] = backendPid();
            return database.sql("SELECT 1 / 0").query(Integer.class).single();
        })).isInstanceOf(DataAccessException.class);
        assertNoContextOn(used[0]);

        String seenByBen = onConnection(connection, () -> tenant.run(ben(), () -> Optional.of(backendPid())
                .filter(pid -> pid == connection).map(pid -> database.sql(profiles).query(String.class).single())));
        assertThat(seenByBen).as("Ben, on the connection that Anna used").isEqualTo("Ben");
    }

    private void assertNoContextOn(int connection) {
        String context = onConnection(connection, () -> Optional.of(backendPid()).filter(pid -> pid == connection)
                .map(pid -> database.sql("""
                        SELECT format('workspace=%s user=%s profiles=%s',
                                      coalesce(nullif(current_setting('app.workspace_id', true), ''), '-'),
                                      coalesce(nullif(current_setting('app.user_id', true), ''), '-'),
                                      (SELECT count(*) FROM cp.candidate_profiles))""").query(String.class).single()));
        assertThat(context).as("on the same connection, after the transaction").isEqualTo("workspace=- user=- profiles=0");
    }

    /** Asks until the pool lends this connection. It lends a thread the one it returned last, so this is fast. */
    private static <T> T onConnection(int connection, Supplier<Optional<T>> work) {
        for (int i = 0; i < 100; i++) {
            Optional<T> result = work.get();
            if (result.isPresent()) {
                return result.get();
            }
        }
        return fail("The pool never lent connection " + connection + " again");
    }

    private int backendPid() {
        return database.sql("SELECT pg_backend_pid()").query(Integer.class).single();
    }

    // ------------------------------------------------------------------------------------------------- the users

    private CurrentUser anna() {
        return users().anna();
    }

    private CurrentUser ben() {
        return users().ben();
    }

    private TestUsers users() {
        synchronized (IsolationTests.class) {
            if (users == null) {
                CurrentUser anna = newUser("anna");
                CurrentUser ben = newUser("ben");
                seed(anna, "Anna");
                seed(ben, "Ben");
                users = new TestUsers(anna, ben);
            }
            return users;
        }
    }

    private CurrentUser newUser(String name) {
        return identities.findActive("user_isolation_" + name + "_" + UUID.randomUUID(), name + "@example.com")
                .orElseThrow();
    }

    private static void seed(CurrentUser user, String name) {
        Map<String, String> values = new HashMap<>(Map.of(
                "workspace", user.workspaceId().toString(),
                "user", user.id().toString(),
                "name", name,
                "tag", "isolation-" + UUID.randomUUID()));
        String sql = Pattern.compile("\\$(\\w+)").matcher(SEED).replaceAll(found -> {
            // Every other name is a new id, the same one each time it appears.
            String value = values.computeIfAbsent(found.group(1), id -> UUID.randomUUID().toString());
            return Matcher.quoteReplacement("'" + value + "'");
        });
        try (Connection admin = TestDatabase.admin("careerpilot"); Statement statement = admin.createStatement()) {
            admin.setAutoCommit(false);
            statement.execute(sql);
            admin.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("The test data could not be written", e);
        }
    }

    private record TestUsers(CurrentUser anna, CurrentUser ben) {

        String nameOf(CurrentUser user) {
            return user.equals(anna) ? "Anna" : "Ben";
        }
    }

    // --------------------------------------------------------------------------------- through the application

    private <T> T as(CurrentUser user, Supplier<T> work) {
        return tenant.run(user, work);
    }

    private long count(String sql, Object... params) {
        return database.sql(sql).params(params).query(Long.class).single();
    }

    /** "3 rows", or "refused" and the SQLSTATE, such as 42501 for "not allowed". */
    private String changedBy(CurrentUser user, String sql) {
        return changed(() -> tenant.run(user, () -> database.sql(sql).update()));
    }

    private String changedByNobody(String sql) {
        return changed(() -> database.sql(sql).update());
    }

    private static String changed(Supplier<Integer> change) {
        try {
            return change.get() + " rows";
        } catch (DataAccessException e) {
            return "refused " + (e.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : e);
        }
    }

    // ------------------------------------------------------------------------------- as the server's administrator

    /** Every table and view that the application can read. Owner: the column that says whose a row is. */
    private record Relation(String name, boolean isView, String owner) {

        UUID ownerOf(CurrentUser user) {
            return name.equals("users") ? user.id() : user.workspaceId();
        }

        @Override
        public String toString() {
            return "cp." + name;
        }
    }

    private static List<Relation> relations() throws SQLException {
        List<Relation> relations = new ArrayList<>();
        try (Connection admin = TestDatabase.admin("careerpilot"); Statement statement = admin.createStatement();
                ResultSet result = statement.executeQuery("""
                        SELECT c.relname, c.relkind = 'v',
                               CASE WHEN c.relname IN ('users', 'workspaces') THEN 'id' ELSE (
                                 SELECT a.attname FROM pg_attribute a
                                  WHERE a.attrelid = c.oid AND NOT a.attisdropped
                                    AND a.attname IN ('workspace_id', 'owner_workspace_id')) END
                          FROM pg_class c
                         WHERE c.relnamespace = 'cp'::regnamespace AND c.relkind IN ('r', 'v')
                           AND has_table_privilege('cp_app', c.oid, 'SELECT')
                         ORDER BY c.relname""")) {
            while (result.next()) {
                relations.add(new Relation(result.getString(1), result.getBoolean(2), result.getString(3)));
            }
        }
        return relations;
    }

    private static List<Relation> userData() throws SQLException {
        return relations().stream().filter(relation -> relation.owner() != null).toList();
    }

    /** The views can only be read, so only tables are tested for changes. */
    private static Stream<Relation> tables() throws SQLException {
        return userData().stream().filter(relation -> !relation.isView());
    }

    /** A column that the application may change. Without one, the update is refused, which the tests accept. */
    private static String updatableColumn(Relation relation) throws SQLException {
        String column = asAdminText("""
                SELECT attname FROM pg_attribute
                 WHERE attrelid = '%s'::regclass AND attnum > 0 AND NOT attisdropped
                   AND has_column_privilege('cp_app', attrelid, attnum, 'UPDATE')
                 ORDER BY attnum LIMIT 1""".formatted(relation));
        return column != null ? column : relation.owner();
    }

    /** Every column except the ones that the database fills in by itself. */
    private static String insertableColumns(Relation relation) throws SQLException {
        return asAdminText("""
                SELECT string_agg(quote_ident(attname), ', ' ORDER BY attnum) FROM pg_attribute
                 WHERE attrelid = '%s'::regclass AND attnum > 0 AND NOT attisdropped
                   AND attgenerated = '' AND attidentity <> 'a'""".formatted(relation));
    }

    /** Changes when any row of this user changes. */
    private static String fingerprint(Relation relation, CurrentUser user) throws SQLException {
        return asAdminText("SELECT md5(coalesce(string_agg(r::text, '|' ORDER BY r::text), '')) FROM " + relation
                + " r WHERE " + relation.owner() + " = '" + relation.ownerOf(user) + "'");
    }

    private static long asAdmin(String sql, Object... params) throws SQLException {
        return Long.parseLong(asAdminText(sql, params));
    }

    private static String asAdminText(String sql, Object... params) throws SQLException {
        try (Connection admin = TestDatabase.admin("careerpilot"); PreparedStatement statement = admin.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }
}
