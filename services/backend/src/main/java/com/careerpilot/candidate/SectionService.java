package com.careerpilot.candidate;

import com.careerpilot.common.error.ApiException;
import com.careerpilot.common.error.ErrorCode;
import com.careerpilot.identity.CurrentUser;
import com.careerpilot.identity.TenantTransaction;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Lists, adds, changes and removes the rows of a section of the profile, such as the skills. Each method finds
 * the profile from the signed-in user, never from the request. Each change is saved as a new version of the
 * profile by {@link ProfileHistory}, and a refused change saves nothing.
 */
@Service
class SectionService {

    private final TenantTransaction tenant;
    private final ProfileHistory history;
    private final JdbcClient database;

    SectionService(TenantTransaction tenant, ProfileHistory history, JdbcClient database) {
        this.tenant = tenant;
        this.history = history;
        this.database = database;
    }

    /** {@code PROFILE_NOT_FOUND} before the candidate creates the profile. */
    <O> List<O> list(CurrentUser user, Section<?, O> section) {
        return tenant.run(user, () -> {
            UUID profile = database.sql("SELECT id FROM cp.candidate_profiles WHERE workspace_id = ?")
                    .param(user.workspaceId())
                    .query(UUID.class)
                    .optional()
                    .orElseThrow(() -> new ApiException(ErrorCode.PROFILE_NOT_FOUND));
            return database.sql(section.select() + " WHERE profile_id = ? ORDER BY " + section.order())
                    .param(profile)
                    .query(section.reader())
                    .list();
        });
    }

    /** {@code SECTION_FULL} at the section's limit, and the section's own code for a duplicate. */
    <I, O> O add(CurrentUser user, Section<I, O> section, I item) {
        return tenant.run(user, () -> {
            UUID id = history.change(user, profile -> {
                int rows = database.sql("SELECT count(*) FROM cp." + section.table() + " WHERE profile_id = ?")
                        .param(profile)
                        .query(Integer.class)
                        .single();
                if (rows >= section.limit()) {
                    throw new ApiException(ErrorCode.SECTION_FULL, "You can save at most %d %s. Remove one before you add another."
                            .formatted(section.limit(), section.plural()));
                }
                refuseDuplicate(section, profile, null, item);
                return section.bind(database.sql(section.insert()), item)
                        .param("workspace", user.workspaceId())
                        .param("profile", profile)
                        .query(UUID.class)
                        .single();
            });
            return read(section, id);
        });
    }

    /** Replaces the row. {@code PROFILE_ITEM_NOT_FOUND} when the profile has no row with this id. */
    <I, O> O change(CurrentUser user, Section<I, O> section, UUID id, I item) {
        return tenant.run(user, () -> {
            history.change(user, profile -> {
                requireRow(section, profile, id);
                refuseDuplicate(section, profile, id, item);
                return section.bind(database.sql(section.update()), item)
                        .param("id", id)
                        .param("profile", profile)
                        .update();
            });
            return read(section, id);
        });
    }

    /** {@code PROFILE_ITEM_NOT_FOUND} when the profile has no row with this id. */
    void remove(CurrentUser user, Section<?, ?> section, UUID id) {
        tenant.run(user, () -> history.change(user, profile -> {
            requireRow(section, profile, id);
            return database.sql("DELETE FROM cp." + section.table() + " WHERE id = ? AND profile_id = ?")
                    .params(id, profile)
                    .update();
        }));
    }

    private void requireRow(Section<?, ?> section, UUID profile, UUID id) {
        boolean found = database.sql("SELECT EXISTS (SELECT 1 FROM cp." + section.table() + " WHERE id = ? AND profile_id = ?)")
                .params(id, profile)
                .query(Boolean.class)
                .single();
        if (!found) {
            throw new ApiException(ErrorCode.PROFILE_ITEM_NOT_FOUND);
        }
    }

    /** Safe without a unique index: the profile is locked, so no other change to it runs at the same time. */
    private <I> void refuseDuplicate(Section<I, ?> section, UUID profile, UUID except, I item) {
        if (section.duplicate() == null) {
            return;
        }
        boolean exists = section.bind(database.sql("""
                        SELECT EXISTS (SELECT 1 FROM cp.%s
                                        WHERE profile_id = :profile AND id IS DISTINCT FROM CAST(:except AS uuid) AND (%s))"""
                        .formatted(section.table(), section.duplicate().condition())), item)
                .param("profile", profile)
                .param("except", except)
                .query(Boolean.class)
                .single();
        if (exists) {
            throw new ApiException(section.duplicate().error());
        }
    }

    private <O> O read(Section<?, O> section, UUID id) {
        return database.sql(section.select() + " WHERE id = ?").param(id).query(section.reader()).single();
    }
}
