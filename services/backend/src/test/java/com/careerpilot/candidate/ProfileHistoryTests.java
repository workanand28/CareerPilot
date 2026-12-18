package com.careerpilot.candidate;

import static com.careerpilot.candidate.TestApi.asAdmin;
import static com.careerpilot.candidate.TestApi.map;
import static com.careerpilot.candidate.TestApi.rowsAsAdmin;
import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * The profile's history (amendment, section 9.2): each change raises {@code profile_version} and saves one copy
 * of the whole profile in {@code candidate_profile_versions}, in the same transaction.
 */
@BackendTest
class ProfileHistoryTests {

    private static final String PROFILE = "/api/v1/candidate/profile";
    private static final String ELIGIBILITY = "/api/v1/candidate/eligibility";
    private static final Map<String, Object> ANNA = map("fullName", "Anna Example", "city", "Pune");
    private static final Map<String, Object> ANSWERS = map("authorizedCountries", List.of("IN"),
            "needsSponsorship", false, "relocation", map("willing", false));

    private final String anna = "user_anna_" + UUID.randomUUID();
    private final TestApi api;

    ProfileHistoryTests(@Autowired RestTestClient client) {
        this.api = new TestApi(client);
    }

    @Test
    void aNewProfileIsVersionOneWithItsCopy() {
        Map<String, Object> created = api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        String profile = (String) created.get("id");

        assertThat(created).containsEntry("version", 1);
        assertThat(versions(profile)).containsExactly("1");
        assertThat(asAdmin("""
                SELECT concat(v.snapshot->'profile'->>'full_name', ',', v.snapshot->'profile'->>'city', ',',
                              v.snapshot->>'skills', v.snapshot->>'projects', v.snapshot->>'experiences',
                              v.snapshot->>'education', v.snapshot->>'certifications')
                  FROM cp.candidate_profile_versions v WHERE v.profile_id = ?::uuid""", profile))
                .isEqualTo("Anna Example,Pune,[][][][][]");
    }

    @Test
    void eachChangeAddsOneVersion() {
        Map<String, Object> created = api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        String profile = (String) created.get("id");

        Map<String, Object> second = api.send(HttpMethod.PUT, PROFILE, anna, map("fullName", "Anna B. Example"), 200);
        Map<String, Object> third = api.send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);

        assertThat(second).containsEntry("version", 2);
        assertThat(third).containsEntry("version", 3).containsEntry("fullName", "Anna B. Example");
        assertThat(Instant.parse((String) second.get("updatedAt"))).isAfter(Instant.parse((String) created.get("updatedAt")));
        assertThat(Instant.parse((String) third.get("updatedAt"))).isAfter(Instant.parse((String) second.get("updatedAt")));
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(third);
        assertThat(versions(profile)).containsExactly("1", "2", "3");

        // Each copy holds the profile as it was at its version.
        assertThat(rowsAsAdmin("""
                SELECT concat_ws(',', v.snapshot->'profile'->>'full_name', v.snapshot->'profile'->>'city',
                                 v.snapshot->'profile'->'work_authorization'->>'needsSponsorship')
                  FROM cp.candidate_profile_versions v WHERE v.profile_id = ?::uuid ORDER BY v.profile_version""", profile))
                .containsExactly("Anna Example,Pune", "Anna B. Example", "Anna B. Example,false");
        // The last copy is the profile as it is now.
        assertThat(asAdmin("""
                SELECT (v.snapshot->'profile' = to_jsonb(p) - 'workspace_id' - 'profile_version' - 'created_at' - 'updated_at')::text
                  FROM cp.candidate_profiles p
                  JOIN cp.candidate_profile_versions v ON v.profile_id = p.id AND v.profile_version = p.profile_version
                 WHERE p.id = ?::uuid""", profile)).isEqualTo("true");
    }

    @Test
    void eachVersionIsSavedByTheUserInTheirOwnWorkspace() {
        String profile = (String) api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201).get("id");
        api.send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);
        String user = (String) api.send(HttpMethod.GET, "/api/v1/me", anna, null, 200).get("id");
        String workspace = (String) api.send(HttpMethod.GET, "/api/v1/workspaces/current", anna, null, 200).get("id");

        assertThat(rowsAsAdmin("""
                SELECT concat(v.created_by, ',', v.workspace_id) FROM cp.candidate_profile_versions v
                 WHERE v.profile_id = ?::uuid ORDER BY v.profile_version""", profile))
                .containsExactly(user + "," + workspace, user + "," + workspace);
    }

    /** Saving the same facts again, as a second click on "Save" does, is no change. */
    @Test
    void aSaveThatChangesNothingAddsNoVersion() {
        Map<String, Object> created = api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        Map<String, Object> same = api.send(HttpMethod.PUT, PROFILE, anna, map("fullName", " Anna Example ",
                "city", "Pune", "headline", "   ", "id", UUID.randomUUID().toString(), "version", 7), 200);

        assertThat(same).isEqualTo(created);
        assertThat(versions((String) created.get("id"))).containsExactly("1");
    }

    @Test
    void aRefusedChangeAddsNoVersion() {
        Map<String, Object> created = api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        api.send(HttpMethod.PUT, PROFILE, anna, map("fullName", ""), 400);
        api.send(HttpMethod.PUT, ELIGIBILITY, anna, map("needsSponsorship", true), 400);
        api.send(HttpMethod.PUT, ELIGIBILITY, anna, map("authorizedCountries", List.of(), "needsSponsorship", true,
                "relocation", map("willing", false, "cities", List.of("Pune"))), 400);
        api.send(HttpMethod.POST, PROFILE, anna, ANNA, 409);

        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(created);
        assertThat(versions((String) created.get("id"))).containsExactly("1");
    }

    /** Eligibility answers are confirmed again each time they are saved, so each save is a change. */
    @Test
    void savingTheSameAnswersAgainConfirmsThemAgain() {
        String profile = (String) api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201).get("id");

        api.send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);
        Map<String, Object> again = api.send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);

        assertThat(again).containsEntry("version", 3);
        assertThat(versions(profile)).containsExactly("1", "2", "3");
    }

    /** Changes that arrive together wait for each other: one version each, with no gap and no copy twice. */
    @Test
    void manyChangesAtOnceGetOneVersionEach() throws Exception {
        String profile = (String) api.send(HttpMethod.POST, PROFILE, anna, ANNA, 201).get("id");
        List<String> names = IntStream.rangeClosed(1, 8).mapToObj(i -> "Anna " + i).toList();

        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(names.size())) {
            for (String name : names) {
                answers.add(threads.submit(() -> api.status(HttpMethod.PUT, PROFILE, anna, map("fullName", name))));
            }
        }

        for (Future<Integer> answer : answers) {
            assertThat(answer.get()).isEqualTo(200);
        }
        assertThat(versions(profile)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9");
        assertThat(rowsAsAdmin("""
                SELECT v.snapshot->'profile'->>'full_name' FROM cp.candidate_profile_versions v
                 WHERE v.profile_id = ?::uuid AND v.profile_version > 1""", profile))
                .containsExactlyInAnyOrderElementsOf(names);
        Map<String, Object> now = api.send(HttpMethod.GET, PROFILE, anna, null, 200);
        assertThat(now).containsEntry("version", 9);
        assertThat(asAdmin("""
                SELECT v.snapshot->'profile'->>'full_name' FROM cp.candidate_profile_versions v
                 WHERE v.profile_id = ?::uuid AND v.profile_version = 9""", profile)).isEqualTo(now.get("fullName"));
    }

    /** The versions of a profile, in order. */
    private static List<String> versions(String profile) {
        return rowsAsAdmin("""
                SELECT profile_version::text FROM cp.candidate_profile_versions
                 WHERE profile_id = ?::uuid ORDER BY profile_version""", profile);
    }
}
