package com.careerpilot.candidate;

import com.careerpilot.candidate.Profile.Eligibility;
import com.careerpilot.candidate.Profile.Relocation;
import com.careerpilot.common.error.ApiException;
import com.careerpilot.common.error.ErrorCode;
import com.careerpilot.identity.CurrentUser;
import com.careerpilot.identity.TenantTransaction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The candidate's profile: one per workspace (v1.0 blueprint, sections 2.4 and 8.3). Each method finds the
 * workspace from the signed-in user, never from the request, and the database shows it no other workspace.
 */
@Service
class ProfileService {

    private static final String COLUMNS = """
            id, full_name, contact_email, phone, headline, summary, experience_months, country_code, city,
            work_authorization::text AS eligibility, profile_version, confirmed_at, created_at, updated_at""";

    private final TenantTransaction tenant;
    private final JdbcClient database;
    private final JsonMapper json;

    ProfileService(TenantTransaction tenant, JdbcClient database, JsonMapper json) {
        this.tenant = tenant;
        this.database = database;
        this.json = json;
    }

    Optional<Profile> find(CurrentUser user) {
        return tenant.run(user, () -> read(user));
    }

    /** Refused with {@code PROFILE_EXISTS} when the workspace has one, also when two requests arrive together. */
    Profile create(CurrentUser user, ProfileDetails details) {
        return tenant.run(user, () -> {
            int added = withDetails(database.sql("""
                    INSERT INTO cp.candidate_profiles
                           (workspace_id, full_name, contact_email, phone, headline, summary, country_code, city)
                    VALUES (:workspace, :fullName, :contactEmail, :phone, :headline, :summary, :countryCode, :city)
                    ON CONFLICT (workspace_id) DO NOTHING"""), user, details).update();
            if (added == 0) {
                throw new ApiException(ErrorCode.PROFILE_EXISTS);
            }
            return read(user).orElseThrow();
        });
    }

    /** Replaces the details. The eligibility answers and the facts from a resume stay as they are. */
    Profile update(CurrentUser user, ProfileDetails details) {
        return tenant.run(user, () -> {
            int changed = withDetails(database.sql("""
                    UPDATE cp.candidate_profiles
                       SET full_name = :fullName, contact_email = :contactEmail, phone = :phone, headline = :headline,
                           summary = :summary, country_code = :countryCode, city = :city, updated_at = now()
                     WHERE workspace_id = :workspace"""), user, details).update();
            return found(changed, user);
        });
    }

    /** Replaces the eligibility answers, in the shape of section 5.3 of the amendment. */
    Profile saveEligibility(CurrentUser user, EligibilityAnswers answers) {
        if (!answers.relocation().willing() && !answers.relocation().cities().isEmpty()) {
            throw ApiException.invalidField("relocation.cities", "must be empty when you do not want to move");
        }
        Eligibility eligibility = new Eligibility(answers.authorizedCountries(), answers.needsSponsorship(),
                new Relocation(answers.relocation().willing(), answers.relocation().cities()), answers.timeZones(),
                Instant.now().truncatedTo(ChronoUnit.MILLIS));
        return tenant.run(user, () -> {
            int changed = database.sql("""
                    UPDATE cp.candidate_profiles SET work_authorization = CAST(:eligibility AS jsonb), updated_at = now()
                     WHERE workspace_id = :workspace""")
                    .param("eligibility", json.writeValueAsString(eligibility))
                    .param("workspace", user.workspaceId())
                    .update();
            return found(changed, user);
        });
    }

    private static StatementSpec withDetails(StatementSpec statement, CurrentUser user, ProfileDetails details) {
        return statement
                .param("workspace", user.workspaceId())
                .param("fullName", details.fullName())
                .param("contactEmail", details.contactEmail())
                .param("phone", details.phone())
                .param("headline", details.headline())
                .param("summary", details.summary())
                .param("countryCode", details.countryCode())
                .param("city", details.city());
    }

    private Profile found(int changed, CurrentUser user) {
        if (changed == 0) {
            throw new ApiException(ErrorCode.PROFILE_NOT_FOUND);
        }
        return read(user).orElseThrow();
    }

    private Optional<Profile> read(CurrentUser user) {
        return database.sql("SELECT " + COLUMNS + " FROM cp.candidate_profiles WHERE workspace_id = ?")
                .param(user.workspaceId())
                .query(this::profile)
                .optional();
    }

    private Profile profile(ResultSet row, int number) throws SQLException {
        return new Profile(
                row.getObject("id", UUID.class),
                row.getString("full_name"),
                row.getString("contact_email"),
                row.getString("phone"),
                row.getString("headline"),
                row.getString("summary"),
                row.getInt("experience_months"),
                row.getString("country_code"),
                row.getString("city"),
                eligibility(row.getString("eligibility")),
                row.getInt("profile_version"),
                instant(row, "confirmed_at"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    /** A new profile has {@code {}}: no answers yet. */
    private Eligibility eligibility(String saved) {
        return "{}".equals(saved) ? null : json.readValue(saved, Eligibility.class);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
