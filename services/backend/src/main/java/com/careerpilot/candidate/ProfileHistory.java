package com.careerpilot.candidate;

import static java.util.stream.Collectors.joining;

import com.careerpilot.common.error.ApiException;
import com.careerpilot.common.error.ErrorCode;
import com.careerpilot.identity.CurrentUser;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The profile's history (amendment, section 9.2). Every change to the profile or one of its sections raises
 * {@code profile_version} and saves a copy of the whole profile in {@code candidate_profile_versions}, in the
 * same transaction as the change. So each version has exactly one copy, and no change is missing from them.
 *
 * <p>Call it inside {@link com.careerpilot.identity.TenantTransaction#run}. It does not open a transaction itself.
 */
@Component
class ProfileHistory {

    /** Each section by its name in a copy, and its table. */
    private static final List<List<String>> SECTIONS = List.of(
            List.of("skills", "candidate_skills"),
            List.of("projects", "candidate_projects"),
            List.of("experiences", "candidate_experiences"),
            List.of("education", "candidate_education"),
            List.of("certifications", "candidate_certifications"));

    /**
     * The copy of profile {@code p}: its row and the rows of its sections, as they are in the database. It leaves
     * out what changes with every version, so two copies are equal when the candidate's facts are.
     */
    private static final String COPY = """
            jsonb_build_object(
              'profile', to_jsonb(p) - 'workspace_id' - 'profile_version' - 'created_at' - 'updated_at'%s)"""
            .formatted(SECTIONS.stream().map(section -> """
                    ,
                      '%s', (SELECT coalesce(jsonb_agg(to_jsonb(x) - 'workspace_id' - 'profile_id' ORDER BY x.id), '[]')
                               FROM cp.%s x WHERE x.profile_id = p.id)""".formatted(section.get(0), section.get(1)))
                    .collect(joining()));

    /**
     * Months of employment (amendment, section 9.2): the confirmed jobs with a start date, counted once where they
     * overlap. Projects never count. A job with no end date counts until today. Each stretch of work counts its
     * whole months.
     */
    private static final String COUNT_MONTHS = """
            UPDATE cp.candidate_profiles p
               SET experience_months = coalesce((
                     SELECT sum(extract(year FROM age(upper(work.stretch), lower(work.stretch))) * 12
                                + extract(month FROM age(upper(work.stretch), lower(work.stretch))))
                       FROM unnest((
                              SELECT range_agg(daterange(e.start_date, least(coalesce(e.end_date, current_date), current_date), '[]'))
                                FROM cp.candidate_experiences e
                               WHERE e.profile_id = p.id AND e.fact_status = 'CONFIRMED' AND e.start_date <= current_date
                            )) AS work(stretch)), 0)
             WHERE p.id = ?""";

    private static final String SAVE_FIRST = """
            INSERT INTO cp.candidate_profile_versions (workspace_id, profile_id, profile_version, snapshot, created_by)
            SELECT p.workspace_id, p.id, p.profile_version, %s, :user
              FROM cp.candidate_profiles p
             WHERE p.id = :profile""".formatted(COPY);

    /** Raises the version and saves the copy, unless the copy equals the last one. */
    private static final String SAVE_IF_CHANGED = """
            WITH fresh AS (
                   SELECT %s AS snapshot FROM cp.candidate_profiles p WHERE p.id = :profile),
                 saved AS (
                   SELECT v.snapshot FROM cp.candidate_profile_versions v
                    WHERE v.profile_id = :profile
                    ORDER BY v.profile_version DESC
                    LIMIT 1),
                 raised AS (
                   UPDATE cp.candidate_profiles p SET profile_version = p.profile_version + 1, updated_at = now()
                    WHERE p.id = :profile
                      AND NOT EXISTS (SELECT 1 FROM fresh, saved WHERE fresh.snapshot = saved.snapshot)
                   RETURNING p.workspace_id, p.id, p.profile_version)
            INSERT INTO cp.candidate_profile_versions (workspace_id, profile_id, profile_version, snapshot, created_by)
            SELECT raised.workspace_id, raised.id, raised.profile_version, fresh.snapshot, :user
              FROM raised, fresh""".formatted(COPY);

    private final JdbcClient database;

    ProfileHistory(JdbcClient database) {
        this.database = database;
    }

    /** Saves version 1 of a profile that was just created. */
    void start(CurrentUser user, UUID profile) {
        requireTransaction();
        database.sql(SAVE_FIRST).param("user", user.id()).param("profile", profile).update();
    }

    /**
     * Runs {@code work} on the candidate's profile and saves the result as the next version. The profile stays
     * locked until the transaction ends, so two changes to one profile wait for each other and get one version
     * each. A change that leaves every fact as it was adds no version. Before the copy, the months of experience
     * are counted again, so they always agree with the jobs.
     *
     * @param work gets the profile's id. What it returns, this returns
     * @throws ApiException {@code PROFILE_NOT_FOUND} when the candidate has no profile yet
     */
    <T> T change(CurrentUser user, Function<UUID, T> work) {
        requireTransaction();
        UUID profile = database.sql("SELECT id FROM cp.candidate_profiles WHERE workspace_id = ? FOR UPDATE")
                .param(user.workspaceId())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.PROFILE_NOT_FOUND));
        T result = work.apply(profile);
        database.sql(COUNT_MONTHS).param(profile).update();
        database.sql(SAVE_IF_CHANGED).param("user", user.id()).param("profile", profile).update();
        return result;
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Change the profile inside TenantTransaction.run, so the copy is saved with it.");
        }
    }
}
