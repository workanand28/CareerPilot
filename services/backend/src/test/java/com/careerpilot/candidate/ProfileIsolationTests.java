package com.careerpilot.candidate;

import static com.careerpilot.candidate.TestApi.asAdmin;
import static com.careerpilot.candidate.TestApi.map;
import static com.careerpilot.candidate.TestApi.rowsAsAdmin;
import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import com.careerpilot.candidate.SectionTests.Kind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * The "wrong user" test for the whole profile (plan, Day 8): Ben cannot read or change Anna's profile, its five
 * sections or its history, whatever ids Ben sends in the headers, the address or the body. Afterwards each of
 * Anna's facts and versions is as it was. All data is made up.
 */
@BackendTest
class ProfileIsolationTests {

    private static final String PROFILE = "/api/v1/candidate/profile";
    private static final String ELIGIBILITY = "/api/v1/candidate/eligibility";
    private static final List<Kind> KINDS = SectionTests.kinds().toList();

    private final String anna = "user_anna_" + UUID.randomUUID();
    private final String ben = "user_ben_" + UUID.randomUUID();
    private final TestApi api;

    private String annasUser;
    private String annasWorkspace;
    private String annasProfile;
    /** The id of Anna's one row in each section, by section. */
    private final Map<Kind, String> annasRows = new LinkedHashMap<>();
    /** Every id of Anna's: none may appear in an answer to Ben. */
    private final List<String> annasIds = new ArrayList<>();
    private Map<String, Object> annasStateBefore;

    ProfileIsolationTests(@Autowired RestTestClient client) {
        this.api = new TestApi(client);
    }

    /** Anna has a profile with eligibility answers and one row in every section. */
    @BeforeEach
    void annaFillsInHerProfile() {
        annasProfile = (String) api.send(HttpMethod.POST, PROFILE, anna, map("fullName", "Anna Example"), 201).get("id");
        api.send(HttpMethod.PUT, ELIGIBILITY, anna, map("authorizedCountries", List.of("IN"), "needsSponsorship", true,
                "relocation", map("willing", true, "cities", List.of("Pune"))), 200);
        for (Kind kind : KINDS) {
            annasRows.put(kind, (String) api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201).get("id"));
        }
        annasUser = (String) api.send(HttpMethod.GET, "/api/v1/me", anna, null, 200).get("id");
        annasWorkspace = (String) api.send(HttpMethod.GET, "/api/v1/workspaces/current", anna, null, 200).get("id");
        annasIds.addAll(List.of(annasUser, annasWorkspace, annasProfile));
        annasIds.addAll(annasRows.values());
        annasStateBefore = annasState();
        assertThat(annasStateBefore.get("versions")).isEqualTo(List.of("1", "2", "3", "4", "5", "6", "7"));
    }

    @Test
    void withoutAProfileBenReachesNothingOfAnnas() {
        for (Kind kind : KINDS) {
            String annasRow = kind.address() + "/" + annasRows.get(kind) + wish(annasRows.get(kind));
            for (Map<String, Object> answer : List.of(
                    asBen(HttpMethod.GET, kind.address() + wish(annasRows.get(kind)), null, 404),
                    asBen(HttpMethod.POST, kind.address() + wish(annasRows.get(kind)), withAnnasIds(kind.changed()), 404),
                    asBen(HttpMethod.PUT, annasRow, withAnnasIds(kind.changed()), 404),
                    asBen(HttpMethod.DELETE, annasRow, null, 404))) {
                assertThat(answer).as(kind.name()).containsEntry("code", "PROFILE_NOT_FOUND");
                assertThat(answer.toString()).doesNotContain(annasIds).doesNotContain("Anna");
            }
        }

        assertThat(annasState()).isEqualTo(annasStateBefore);
        assertThat(asAdmin("""
                SELECT count(*)::text FROM cp.candidate_profiles p
                  JOIN cp.workspace_members m ON m.workspace_id = p.workspace_id
                  JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ?""", ben)).isEqualTo("0");
    }

    @Test
    void withAProfileBenSeesAndChangesOnlyBensOwn() {
        String bensProfile = (String) asBen(HttpMethod.POST, PROFILE + wish(annasProfile),
                withAnnasIds(map("fullName", "Ben Example")), 201).get("id");

        for (Kind kind : KINDS) {
            String annasRow = kind.address() + "/" + annasRows.get(kind) + wish(annasRows.get(kind));

            // Ben's list is Ben's own, still empty.
            List<Map<String, Object>> bensList = api.list(kind.address() + wish(annasRows.get(kind)), ben);
            assertThat(bensList).as(kind.name()).isEmpty();

            // Anna's row cannot be changed or removed. The answer is the one for an id that does not exist.
            for (Map<String, Object> answer : List.of(
                    asBen(HttpMethod.PUT, annasRow, withAnnasIds(kind.changed()), 404),
                    asBen(HttpMethod.DELETE, annasRow, null, 404))) {
                assertThat(answer).as(kind.name()).containsEntry("code", "PROFILE_ITEM_NOT_FOUND");
                assertThat(answer.toString()).doesNotContain(annasIds).doesNotContain("Anna");
            }

            // What Ben adds goes into Ben's profile, also with Anna's ids in the request. The same skill as
            // Anna's is not a duplicate: each profile has its own.
            Map<String, Object> bens = asBen(HttpMethod.POST, kind.address() + wish(annasRows.get(kind)),
                    withAnnasIds(kind.full()), 201);
            assertThat(api.list(kind.address(), ben)).containsExactly(bens);
            assertThat(bens.toString()).doesNotContain(annasIds);
        }

        assertThat(annasState()).isEqualTo(annasStateBefore);
        // Ben's history has Ben's six versions: the profile and one row in each section. Refused changes add none.
        assertThat(versions(bensProfile)).containsExactly("1", "2", "3", "4", "5", "6");
        // In the database, each row that Ben added is in Ben's profile and workspace.
        for (Kind kind : KINDS) {
            assertThat(rowsAsAdmin("SELECT concat(profile_id, ',', workspace_id) FROM cp.candidate_" + kind.name()
                    + " WHERE profile_id IN (?::uuid, ?::uuid) ORDER BY profile_id = ?::uuid",
                    annasProfile, bensProfile, bensProfile))
                    .as(kind.name())
                    .containsExactly(annasProfile + "," + annasWorkspace, bensProfile + "," + workspaceOf(bensProfile));
        }
    }

    /** Ben changes Ben's own profile many times. Anna's history gets none of these versions. */
    @Test
    void bensChangesAddNoVersionToAnnasHistory() {
        asBen(HttpMethod.POST, PROFILE, withAnnasIds(map("fullName", "Ben Example")), 201);
        asBen(HttpMethod.PUT, PROFILE + wish(annasProfile), withAnnasIds(map("fullName", "Ben B. Example")), 200);
        asBen(HttpMethod.PUT, ELIGIBILITY + wish(annasProfile), withAnnasIds(map("authorizedCountries", List.of("US"),
                "needsSponsorship", false, "relocation", map("willing", false))), 200);
        for (Kind kind : KINDS) {
            String id = (String) asBen(HttpMethod.POST, kind.address(), withAnnasIds(kind.numbered().apply(1)), 201).get("id");
            asBen(HttpMethod.DELETE, kind.address() + "/" + id + wish(annasRows.get(kind)), null, 204);
        }

        assertThat(annasState()).isEqualTo(annasStateBefore);
        assertThat(asAdmin("""
                SELECT count(*)::text FROM cp.candidate_profile_versions v
                  JOIN cp.workspace_members m ON m.workspace_id = v.workspace_id
                  JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ? AND v.created_by = u.id""", ben)).isEqualTo("13");
    }

    /** Everything of Anna's that Ben might change: what Anna reads, and her versions in the database. */
    private Map<String, Object> annasState() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("profile", api.send(HttpMethod.GET, PROFILE, anna, null, 200));
        for (Kind kind : KINDS) {
            state.put(kind.name(), api.list(kind.address(), anna));
        }
        state.put("versions", versions(annasProfile));
        state.put("last copy", asAdmin("""
                SELECT snapshot::text FROM cp.candidate_profile_versions
                 WHERE profile_id = ?::uuid ORDER BY profile_version DESC LIMIT 1""", annasProfile));
        return state;
    }

    private Map<String, Object> asBen(HttpMethod method, String address, Object body, int status) {
        return api.sendWithIds(method, address, ben, body, status, annasUser, annasWorkspace);
    }

    /** Anna's ids in the address, as if they could choose whose data to use. */
    private String wish(String annasRow) {
        return "?id=%s&profileId=%s&userId=%s&workspaceId=%s".formatted(annasRow, annasProfile, annasUser, annasWorkspace);
    }

    /** The request, with Anna's ids in the body too. */
    private Map<String, Object> withAnnasIds(Map<String, Object> request) {
        Map<String, Object> body = new LinkedHashMap<>(request);
        body.putAll(map("profileId", annasProfile, "workspaceId", annasWorkspace, "userId", annasUser));
        return body;
    }

    private static List<String> versions(String profile) {
        return rowsAsAdmin("""
                SELECT profile_version::text FROM cp.candidate_profile_versions
                 WHERE profile_id = ?::uuid ORDER BY profile_version""", profile);
    }

    private static String workspaceOf(String profile) {
        return asAdmin("SELECT workspace_id::text FROM cp.candidate_profiles WHERE id = ?::uuid", profile);
    }
}
