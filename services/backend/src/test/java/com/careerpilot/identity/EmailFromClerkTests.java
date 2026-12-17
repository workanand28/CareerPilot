package com.careerpilot.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import com.careerpilot.database.TestDatabase;
import com.careerpilot.security.FakeClerk;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.json.JsonMapper;

/** A token without the claim "email": the backend asks Clerk's API for the address of a new user. */
@BackendTest
@ExtendWith(OutputCaptureExtension.class)
class EmailFromClerkTests {

    private static final String ME = "/api/v1/me";

    /** New for each test. */
    private final String anna = "user_anna_" + UUID.randomUUID();
    private final String ben = "user_ben_" + UUID.randomUUID();

    @Autowired
    private RestTestClient client;

    @Test
    void aNewUserWithoutTheClaimGetsTheirPrimaryEmailFromClerk() {
        FakeClerk.addUser(anna, "anna@example.com");

        assertThat(get(anna, null, 200)).containsEntry("email", "anna@example.com");
        assertThat(FakeClerk.requestsFor(anna)).isEqualTo(1);
    }

    /** Clerk sends a name it does not know back as text, such as "{{user.mail}}". */
    @ParameterizedTest
    @ValueSource(strings = {"", "{{user.mail}}"})
    void aClaimThatIsNotAnEmailIsIgnored(String claim) {
        FakeClerk.addUser(anna, "anna@example.com");

        assertThat(get(anna, claim, 200)).containsEntry("email", "anna@example.com");
    }

    @Test
    void anEmailInTheTokenIsUsedAndClerkIsNotAsked() {
        assertThat(get(anna, "anna@example.com", 200)).containsEntry("email", "anna@example.com");
        assertThat(FakeClerk.requestsFor(anna)).isZero();
    }

    @Test
    void aKnownUserIsNotLookedUpAgain() {
        // Without a request, so the backend does not remember this user yet.
        asAdmin("SELECT user_id::text FROM cp.bootstrap_identity(?, 'anna@example.com')", anna);

        assertThat(get(anna, null, 200)).containsEntry("email", "anna@example.com");
        assertThat(FakeClerk.requestsFor(anna)).isZero();
    }

    /** The "wrong user" test: the backend asks Clerk about the user of the token, whatever the request says. */
    @Test
    void eachUserGetsOnlyTheirOwnEmail() {
        FakeClerk.addUser(anna, "anna@example.com");
        FakeClerk.addUser(ben, "ben@example.com");
        get(anna, null, 200);

        Map<?, ?> bens = client.get().uri(ME + "?clerkUserId=" + anna + "&email=anna@example.com")
                .headers(headers -> headers.setBearerAuth(FakeClerk.token(ben, null)))
                .header("X-Clerk-User-Id", anna).exchange()
                .expectStatus().isOk().expectBody(Map.class).returnResult().getResponseBody();

        assertThat(bens.get("email")).isEqualTo("ben@example.com");
        assertThat(bens.toString()).doesNotContain("anna");
        assertThat(FakeClerk.requestsFor(anna)).isEqualTo(1);
        assertThat(FakeClerk.requestsFor(ben)).isEqualTo(1);
    }

    /** The dashboard sends several requests at once for a user we have never seen. They ask Clerk once. */
    @Test
    void manyFirstRequestsAtOnceAskClerkOnce() throws Exception {
        FakeClerk.addUser(anna, "anna@example.com");
        List<Future<Object>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                answers.add(threads.submit(() -> get(anna, null, 200).get("id")));
            }
        }

        assertThat(answers).extracting(Future::get).containsOnly(answers.getFirst().get());
        assertThat(FakeClerk.requestsFor(anna)).isEqualTo(1);
    }

    /** Clerk asks us to wait, or has a problem. The website shows "try again". */
    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503})
    void whenClerkCannotAnswerTheClientIsAskedToTryAgain(int status) {
        FakeClerk.failFor(anna, status);

        assertThat(get(anna, null, 503)).containsEntry("code", "SERVICE_UNAVAILABLE");
        assertThat(accountsOf(anna)).isZero();
    }

    @Test
    void whenTheConnectionBreaksTheClientIsAskedToTryAgain() {
        FakeClerk.breakConnectionFor(anna);

        assertThat(get(anna, null, 503)).containsEntry("code", "SERVICE_UNAVAILABLE");
        assertThat(accountsOf(anna)).isZero();
    }

    /** A wrong CLERK_SECRET_KEY must be easy to find in the log, but the key itself must never be there. */
    @Test
    void whenClerkRefusesOurKeyTheLogSaysSoWithoutTheKey(CapturedOutput output) {
        FakeClerk.failFor(anna, 401);

        String body = client.get().uri(ME).headers(headers -> headers.setBearerAuth(FakeClerk.token(anna, null)))
                .exchange().expectStatus().isEqualTo(500).expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).doesNotContain(FakeClerk.SECRET_KEY, "Clerk", "CLERK_SECRET_KEY");
        assertThat(output).contains("CLERK_SECRET_KEY").doesNotContain(FakeClerk.SECRET_KEY);
        assertThat(accountsOf(anna)).isZero();
    }

    /** For example, the user was deleted in Clerk a moment ago. */
    @Test
    void aUserThatClerkDoesNotKnowGetsNoAccount() {
        get(anna, null, 500);

        assertThat(FakeClerk.requestsFor(anna)).isEqualTo(1);
        assertThat(accountsOf(anna)).isZero();
    }

    @Test
    void anAddressThatIsNotVerifiedIsNotSaved() {
        FakeClerk.addUserWithUnverifiedEmail(anna, "anna@example.com");

        get(anna, null, 500);

        assertThat(accountsOf(anna)).isZero();
    }

    /** It also stops on a key that looks wrong, and does not print it: it may be a real key with a typing mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"", "pk_test_bm90LWEtc2VjcmV0", "sk_prod_bm90LWEtc2VjcmV0", "sk_test_has a space"})
    void theBackendDoesNotStartWithoutTheSecretKey(String key) {
        new ApplicationContextRunner()
                .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
                .withUserConfiguration(ClerkUsers.class)
                .withPropertyValues("careerpilot.clerk.api-url=https://api.clerk.com/v1", "careerpilot.clerk.secret-key=" + key)
                .run(context -> {
                    assertThat(context).hasFailed();
                    StringWriter failure = new StringWriter();
                    context.getStartupFailure().printStackTrace(new PrintWriter(failure));
                    assertThat(failure.toString()).contains("CLERK_SECRET_KEY");
                    if (!key.isEmpty()) {
                        assertThat(failure.toString()).doesNotContain(key);
                    }
                });
    }

    @Test
    void theBackendStartsWithAKeyThatLooksRight() {
        new ApplicationContextRunner()
                .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
                .withUserConfiguration(ClerkUsers.class)
                .withPropertyValues("careerpilot.clerk.api-url=https://api.clerk.com/v1",
                        "careerpilot.clerk.secret-key=" + FakeClerk.SECRET_KEY)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void theSettingsNeverShowTheKey() {
        assertThat(new ClerkSettings(FakeClerk.SECRET_KEY, URI.create("https://api.clerk.com/v1")).toString())
                .doesNotContain(FakeClerk.SECRET_KEY);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> get(String clerkUserId, String email, int status) {
        return client.get().uri(ME)
                .headers(headers -> headers.setBearerAuth(FakeClerk.token(clerkUserId, email))).exchange()
                .expectStatus().isEqualTo(status).expectBody(Map.class).returnResult().getResponseBody();
    }

    private static int accountsOf(String clerkUserId) {
        return Integer.parseInt(asAdmin("SELECT count(*)::text FROM cp.users WHERE clerk_user_id = ?", clerkUserId));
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
