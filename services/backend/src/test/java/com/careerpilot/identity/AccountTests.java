package com.careerpilot.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import com.careerpilot.database.TestDatabase;
import com.careerpilot.security.FakeClerk;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.client.RestTestClient;

/** GET /me and GET /workspaces/current, from the token to the database. */
@BackendTest
class AccountTests {

    private static final String ME = "/api/v1/me";
    private static final String WORKSPACE = "/api/v1/workspaces/current";

    /** New for each test. */
    private final String anna = "user_anna_" + UUID.randomUUID();
    private final String ben = "user_ben_" + UUID.randomUUID();

    @Autowired
    private RestTestClient client;

    @Test
    void aNewUserGetsTheirOwnFreeWorkspace() {
        assertThat(get(ME, anna, "anna@example.com", 200)).containsOnlyKeys("id", "email")
                .containsEntry("email", "anna@example.com");
        assertThat(get(WORKSPACE, anna, "anna@example.com", 200)).containsOnlyKeys("id", "name", "timezone", "role", "plan")
                .containsEntry("name", "Personal workspace").containsEntry("timezone", "Asia/Kolkata")
                .containsEntry("role", "OWNER").containsEntry("plan", Map.of("code", "FREE", "name", "Free"));
    }

    @Test
    void theNextSignInFindsTheSameAccountAndSavesANewEmail() {
        Object user = get(ME, anna, "anna@example.com", 200).get("id");
        Object workspace = get(WORKSPACE, anna, "anna@example.com", 200).get("id");

        assertThat(get(ME, anna, "anna.new@example.com", 200))
                .containsEntry("id", user).containsEntry("email", "anna.new@example.com");
        assertThat(get(WORKSPACE, anna, "anna.new@example.com", 200)).containsEntry("id", workspace);
    }

    /** The dashboard sends several requests at once, also for a user we have never seen. */
    @Test
    void manyFirstRequestsAtOnceCreateOneWorkspace() throws Exception {
        List<Future<Object>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                answers.add(threads.submit(() -> get(WORKSPACE, anna, "anna@example.com", 200).get("id")));
            }
        }

        assertThat(answers).extracting(Future::get).containsOnly(answers.getFirst().get());
        assertThat(asAdmin("""
                SELECT count(*)::text FROM cp.workspace_members m JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ?""", anna)).isEqualTo("1");
    }

    /** The "wrong user" test: whatever Ben sends, he gets his own data. */
    @Test
    void aUserCannotReachTheAccountOfAnotherUser() {
        Object annasId = get(ME, anna, "anna@example.com", 200).get("id");
        Object annasWorkspace = get(WORKSPACE, anna, "anna@example.com", 200).get("id");
        Object bensId = get(ME, ben, "ben@example.com", 200).get("id");
        Object bensWorkspace = get(WORKSPACE, ben, "ben@example.com", 200).get("id");
        assertThat(bensId).isNotEqualTo(annasId);
        assertThat(bensWorkspace).isNotEqualTo(annasWorkspace);

        String wish = "?id=%s&userId=%s&workspaceId=%s".formatted(annasId, annasId, annasWorkspace);
        for (String address : List.of(ME, WORKSPACE)) {
            Map<?, ?> answer = client.get().uri(address + wish)
                    .headers(headers -> headers.setBearerAuth(FakeClerk.token(ben, "ben@example.com")))
                    .header("X-Workspace-Id", annasWorkspace.toString()).header("X-User-Id", annasId.toString()).exchange()
                    .expectStatus().isOk().expectBody(Map.class).returnResult().getResponseBody();
            assertThat(answer.get("id")).isEqualTo(address.equals(ME) ? bensId : bensWorkspace);
            assertThat(answer.toString()).doesNotContain("anna", annasId.toString(), annasWorkspace.toString());
        }
    }

    @Test
    void aDeletedUserIsRefusedAndTheErasedEmailStaysErased() {
        create(anna);
        asAdmin("UPDATE cp.users SET status = 'DELETED', email = 'erased@invalid' WHERE clerk_user_id = ? RETURNING ''", anna);

        assertRefused(anna, "anna@example.com");
        assertThat(asAdmin("SELECT email FROM cp.users WHERE clerk_user_id = ?", anna)).isEqualTo("erased@invalid");
    }

    /** The last step of deleting an account removes the workspace. A late request must not make a new one. */
    @Test
    void aDeletedUserWithoutAWorkspaceDoesNotGetANewOne() {
        create(anna);
        asAdmin("UPDATE cp.users SET status = 'DELETED' WHERE clerk_user_id = ? RETURNING ''", anna);
        deleteWorkspaceOf(anna);

        assertRefused(anna, "anna@example.com");
        assertThat(asAdmin("""
                SELECT count(*)::text FROM cp.workspace_members m JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ?""", anna)).isEqualTo("0");
    }

    @Test
    void anActiveUserWithoutAWorkspaceGetsANewOne() {
        create(anna);
        deleteWorkspaceOf(anna);

        get(WORKSPACE, anna, "anna@example.com", 200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DELETING"})
    void aWorkspaceThatIsNotActiveIsRefused(String status) {
        create(anna);
        asAdmin("""
                UPDATE cp.workspaces SET status = '%s' WHERE id = (
                  SELECT m.workspace_id FROM cp.workspace_members m JOIN cp.users u ON u.id = m.user_id
                   WHERE u.clerk_user_id = ?) RETURNING ''""".formatted(status), anna);

        assertRefused(anna, "anna@example.com");
    }

    /** Nobody has added the claim in the Clerk dashboard, or its name has a typing mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"", "{{user.mail}}"})
    void withoutAnEmailNoAccountIsCreated(String email) {
        get(ME, anna, email.isEmpty() ? null : email, 500);

        assertThat(asAdmin("SELECT count(*)::text FROM cp.users WHERE clerk_user_id = ?", anna)).isEqualTo("0");
    }

    @Test
    void aKnownUserDoesNotNeedTheEmailClaim() {
        create(anna);

        assertThat(get(ME, anna, null, 200)).containsEntry("email", "anna@example.com");
    }

    /** Every address checks this, not only the ones that read the account. */
    private void assertRefused(String clerkUserId, String email) {
        for (String address : List.of(ME, WORKSPACE, "/api/v1/does-not-exist")) {
            assertThat(get(address, clerkUserId, email, 403)).containsEntry("code", "ACCOUNT_NOT_ACTIVE");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> get(String address, String clerkUserId, String email, int status) {
        return client.get().uri(address)
                .headers(headers -> headers.setBearerAuth(FakeClerk.token(clerkUserId, email))).exchange()
                .expectStatus().isEqualTo(status).expectBody(Map.class).returnResult().getResponseBody();
    }

    /** Without a request, so the backend does not remember this user yet. */
    private static void create(String clerkUserId) {
        asAdmin("SELECT user_id::text FROM cp.bootstrap_identity(?, 'anna@example.com')", clerkUserId);
    }

    private static void deleteWorkspaceOf(String clerkUserId) {
        asAdmin("""
                DELETE FROM cp.workspaces WHERE id = (
                  SELECT m.workspace_id FROM cp.workspace_members m JOIN cp.users u ON u.id = m.user_id
                   WHERE u.clerk_user_id = ?) RETURNING ''""", clerkUserId);
    }

    private static String asAdmin(String sql, String clerkUserId) {
        try (Connection admin = TestDatabase.admin("careerpilot"); PreparedStatement statement = admin.prepareStatement(sql)) {
            statement.setString(1, clerkUserId);
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getString(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
