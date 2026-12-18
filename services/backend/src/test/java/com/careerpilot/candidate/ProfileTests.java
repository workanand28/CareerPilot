package com.careerpilot.candidate;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import com.careerpilot.database.TestDatabase;
import com.careerpilot.security.FakeClerk;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** GET, POST and PUT /candidate/profile and PUT /candidate/eligibility, from the token to the database. */
@BackendTest
class ProfileTests {

    private static final String PROFILE = "/api/v1/candidate/profile";
    private static final String ELIGIBILITY = "/api/v1/candidate/eligibility";
    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {
    };

    private static final Map<String, Object> ANNA = map(
            "fullName", "Anna Example",
            "contactEmail", "anna.jobs@example.com",
            "phone", "+91 98765 43210",
            "headline", "Java backend developer",
            "summary", "Builds REST APIs with Spring Boot.",
            "countryCode", "IN",
            "city", "Pune");

    private static final Map<String, Object> ANSWERS = map(
            "authorizedCountries", List.of("IN"),
            "needsSponsorship", true,
            "relocation", map("willing", true, "cities", List.of("Bengaluru")),
            "timeZones", List.of("Asia/Kolkata"));

    /** New for each test. */
    private final String anna = "user_anna_" + UUID.randomUUID();
    private final String ben = "user_ben_" + UUID.randomUUID();

    @Autowired
    private RestTestClient client;

    @Test
    void aNewUserHasNoProfileYet() {
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 404)).containsEntry("code", "PROFILE_NOT_FOUND")
                .containsEntry("message", "You have not created your profile yet.");
    }

    @Test
    void aProfileIsCreatedAndReadBack() {
        Instant before = Instant.now();
        Map<String, Object> created = client.post().uri(PROFILE).headers(h -> h.setBearerAuth(token(anna)))
                .contentType(MediaType.APPLICATION_JSON).body(ANNA).exchange()
                .expectStatus().isCreated()
                .expectHeader().valueEquals("Location", PROFILE)
                .expectBody(MAP).returnResult().getResponseBody();

        assertThat(created).containsOnlyKeys("id", "fullName", "contactEmail", "phone", "headline", "summary",
                        "experienceMonths", "countryCode", "city", "eligibility", "version", "confirmedAt", "createdAt",
                        "updatedAt")
                .containsAllEntriesOf(ANNA)
                .containsEntry("experienceMonths", 0).containsEntry("eligibility", null).containsEntry("version", 1)
                .containsEntry("confirmedAt", null);
        assertThat(Instant.parse((String) created.get("createdAt"))).isAfter(before.minusSeconds(5));
        assertThat(created.get("updatedAt")).isEqualTo(created.get("createdAt"));
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(created);
    }

    @Test
    void onlyTheNameIsNeeded() {
        assertThat(send(HttpMethod.POST, PROFILE, anna, Map.of("fullName", "Anna"), 201))
                .containsEntry("fullName", "Anna").containsEntry("contactEmail", null).containsEntry("phone", null)
                .containsEntry("headline", null).containsEntry("summary", null).containsEntry("countryCode", null)
                .containsEntry("city", null);
    }

    @Test
    void whatTheCandidateTypedIsTidied() {
        assertThat(send(HttpMethod.POST, PROFILE, anna, map(
                        "fullName", "  Anna Example \n", "countryCode", " in ", "headline", "   ", "city", "\tPune "), 201))
                .containsEntry("fullName", "Anna Example").containsEntry("countryCode", "IN")
                .containsEntry("headline", null).containsEntry("city", "Pune");
    }

    @Test
    void aSecondProfileIsRefused() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        assertThat(send(HttpMethod.POST, PROFILE, anna, Map.of("fullName", "Someone Else"), 409))
                .containsEntry("code", "PROFILE_EXISTS");
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("fullName", "Anna Example");
    }

    /** A double click on "Save" sends the first request twice. */
    @Test
    void manyCreatesAtOnceMakeOneProfile() throws Exception {
        send(HttpMethod.GET, PROFILE, anna, null, 404);
        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                answers.add(threads.submit(() -> client.post().uri(PROFILE).headers(h -> h.setBearerAuth(token(anna)))
                        .contentType(MediaType.APPLICATION_JSON).body(ANNA).exchange()
                        .returnResult().getStatus().value()));
            }
        }

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> answer : answers) {
            statuses.add(answer.get());
        }
        assertThat(statuses).containsExactlyInAnyOrder(201, 409, 409, 409, 409, 409, 409, 409);
        assertThat(asAdmin("""
                SELECT count(*)::text FROM cp.candidate_profiles p
                  JOIN cp.workspace_members m ON m.workspace_id = p.workspace_id
                  JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ?""", anna)).isEqualTo("1");
    }

    @Test
    void anUpdateReplacesTheDetails() {
        Map<String, Object> created = send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        Map<String, Object> updated = send(HttpMethod.PUT, PROFILE, anna,
                Map.of("fullName", "Anna B. Example", "city", "Mumbai"), 200);

        assertThat(updated).containsEntry("id", created.get("id")).containsEntry("fullName", "Anna B. Example")
                .containsEntry("city", "Mumbai").containsEntry("contactEmail", null).containsEntry("phone", null)
                .containsEntry("headline", null).containsEntry("summary", null).containsEntry("countryCode", null)
                .containsEntry("createdAt", created.get("createdAt"));
        assertThat(Instant.parse((String) updated.get("updatedAt"))).isAfter(Instant.parse((String) created.get("createdAt")));
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(updated);
    }

    @Test
    void anUpdateBeforeTheProfileExistsIsRefusedAndCreatesNothing() {
        assertThat(send(HttpMethod.PUT, PROFILE, anna, ANNA, 404)).containsEntry("code", "PROFILE_NOT_FOUND");
        assertThat(send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 404)).containsEntry("code", "PROFILE_NOT_FOUND");

        send(HttpMethod.GET, PROFILE, anna, null, 404);
    }

    /** These come from the backend, the resume or the database. Sending them changes nothing. */
    @Test
    void fieldsThatTheCandidateCannotTypeAreIgnored() {
        Map<String, Object> created = send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        Map<String, Object> tricks = map("id", UUID.randomUUID().toString(), "workspaceId", UUID.randomUUID().toString(),
                "experienceMonths", 120, "version", 99, "confirmedAt", "2026-01-01T00:00:00Z",
                "createdAt", "2020-01-01T00:00:00Z", "updatedAt", "2020-01-01T00:00:00Z", "eligibility", ANSWERS);
        Map<String, Object> request = new LinkedHashMap<>(ANNA);
        request.putAll(tricks);

        Map<String, Object> updated = send(HttpMethod.PUT, PROFILE, anna, request, 200);
        assertThat(updated).containsEntry("id", created.get("id")).containsEntry("experienceMonths", 0)
                .containsEntry("version", 1).containsEntry("confirmedAt", null).containsEntry("eligibility", null)
                .containsEntry("createdAt", created.get("createdAt"));
        assertThat(send(HttpMethod.POST, PROFILE, ben, request, 201)).containsEntry("experienceMonths", 0)
                .containsEntry("version", 1).containsEntry("confirmedAt", null).containsEntry("eligibility", null)
                .doesNotContainEntry("id", tricks.get("id"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wrongDetails")
    void wrongDetailsAreRefusedAndChangeNothing(String field, Object value) {
        Map<String, Object> request = new LinkedHashMap<>(ANNA);
        request.put(field, value);

        assertInvalid(send(HttpMethod.POST, PROFILE, anna, request, 400), field);
        send(HttpMethod.GET, PROFILE, anna, null, 404);

        Map<String, Object> saved = send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        assertInvalid(send(HttpMethod.PUT, PROFILE, anna, request, 400), field);
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(saved);
    }

    static Stream<Arguments> wrongDetails() {
        return Stream.of(
                Arguments.of("fullName", null),
                Arguments.of("fullName", "   "),
                Arguments.of("fullName", "A".repeat(201)),
                Arguments.of("contactEmail", "not an email"),
                Arguments.of("phone", "call me"),
                Arguments.of("phone", "9".repeat(31)),
                Arguments.of("headline", "H".repeat(201)),
                Arguments.of("summary", "S".repeat(4001)),
                Arguments.of("countryCode", "XX"),
                Arguments.of("countryCode", "IND"),
                Arguments.of("city", "C".repeat(101)));
    }

    @Test
    void theLongestAllowedTextsAreSaved() {
        Map<String, Object> request = map("fullName", "A".repeat(200), "headline", "H".repeat(200),
                "summary", "S".repeat(4000), "city", "C".repeat(100), "phone", "9".repeat(30));

        assertThat(send(HttpMethod.POST, PROFILE, anna, request, 201)).containsAllEntriesOf(request);
    }

    @Test
    void aRequestThatIsNotJsonIsRefused() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT)) {
            String answer = client.method(method).uri(PROFILE).headers(h -> h.setBearerAuth(token(anna)))
                    .contentType(MediaType.APPLICATION_JSON).body("{\"fullName\": ").exchange()
                    .expectStatus().isBadRequest().expectBody(String.class).returnResult().getResponseBody();
            assertThat(answer).contains("\"code\":\"INVALID_REQUEST\"").doesNotContain("Jackson", "tools.", "line:");
            assertThat(send(method, PROFILE, anna, null, 400)).containsEntry("code", "INVALID_REQUEST");
        }
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("fullName", "Anna Example");
    }

    @Test
    void eligibilityIsSavedInTheShapeOfTheAmendment() {
        Map<String, Object> created = send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        Instant before = Instant.now().minusSeconds(1);

        Map<String, Object> profile = send(HttpMethod.PUT, ELIGIBILITY, anna, map(
                "authorizedCountries", List.of("in", "IN", " us "),
                "needsSponsorship", true,
                "relocation", map("willing", true, "cities", List.of(" Pune", "Pune", "Bengaluru")),
                "timeZones", List.of("Asia/Kolkata")), 200);

        Map<String, Object> eligibility = object(profile.get("eligibility"));
        assertThat(eligibility).containsOnlyKeys("authorizedCountries", "needsSponsorship", "relocation", "timeZones",
                        "confirmedAt")
                .containsEntry("authorizedCountries", List.of("IN", "US")).containsEntry("needsSponsorship", true)
                .containsEntry("relocation", Map.of("willing", true, "cities", List.of("Pune", "Bengaluru")))
                .containsEntry("timeZones", List.of("Asia/Kolkata"));
        assertThat(Instant.parse((String) eligibility.get("confirmedAt"))).isBetween(before, Instant.now());
        // The details stay as they were.
        assertThat(profile).containsAllEntriesOf(ANNA).containsEntry("createdAt", created.get("createdAt"));
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(profile);

        assertThat(asAdmin("""
                SELECT (work_authorization - 'confirmedAt' = '{"authorizedCountries": ["IN", "US"], "needsSponsorship": true,
                          "relocation": {"willing": true, "cities": ["Pune", "Bengaluru"]}, "timeZones": ["Asia/Kolkata"]}'
                        AND work_authorization ->> 'confirmedAt' ~ '^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?Z$')::text
                  FROM cp.candidate_profiles WHERE id = ?::uuid""", (String) created.get("id"))).isEqualTo("true");
    }

    @Test
    void newAnswersReplaceTheOldOnesAndTheDetailsKeepThem() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        send(HttpMethod.PUT, ELIGIBILITY, anna, map("authorizedCountries", List.of("IN", "US"), "needsSponsorship", true,
                "relocation", map("willing", true, "cities", List.of("Pune")), "timeZones", List.of("Asia/Kolkata")), 200);

        Map<String, Object> profile = send(HttpMethod.PUT, ELIGIBILITY, anna, map("authorizedCountries", List.of("IN"),
                "needsSponsorship", false, "relocation", map("willing", false)), 200);
        assertThat(object(profile.get("eligibility"))).containsEntry("authorizedCountries", List.of("IN"))
                .containsEntry("needsSponsorship", false)
                .containsEntry("relocation", Map.of("willing", false, "cities", List.of()))
                .containsEntry("timeZones", List.of());

        Map<String, Object> afterDetails = send(HttpMethod.PUT, PROFILE, anna, Map.of("fullName", "Anna B."), 200);
        assertThat(afterDetails.get("eligibility")).isEqualTo(profile.get("eligibility"));
    }

    @Test
    void noCountryIsAnAnswerToo() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);

        Map<String, Object> profile = send(HttpMethod.PUT, ELIGIBILITY, anna, map("authorizedCountries", List.of(),
                "needsSponsorship", true, "relocation", map("willing", true)), 200);
        assertThat(object(profile.get("eligibility"))).containsEntry("authorizedCountries", List.of())
                .containsEntry("relocation", Map.of("willing", true, "cities", List.of()));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("wrongAnswers")
    void wrongAnswersAreRefusedAndChangeNothing(String field, Map<String, Object> change) {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        Map<String, Object> saved = send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);
        Map<String, Object> request = new LinkedHashMap<>(ANSWERS);
        request.putAll(change);

        assertInvalid(send(HttpMethod.PUT, ELIGIBILITY, anna, request, 400), field);
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(saved);
    }

    static Stream<Arguments> wrongAnswers() {
        List<String> tooManyCities = Stream.iterate(1, i -> i + 1).limit(21).map(i -> "City " + i).toList();
        return Stream.of(
                Arguments.of("authorizedCountries", map("authorizedCountries", null)),
                Arguments.of("authorizedCountries[1]", map("authorizedCountries", List.of("IN", "XX"))),
                Arguments.of("authorizedCountries[0]", map("authorizedCountries", List.of("India"))),
                Arguments.of("authorizedCountries[0]", map("authorizedCountries", Arrays.asList((String) null))),
                Arguments.of("needsSponsorship", map("needsSponsorship", null)),
                Arguments.of("relocation", map("relocation", null)),
                Arguments.of("relocation.willing", map("relocation", map("cities", List.of("Pune")))),
                Arguments.of("relocation.cities", map("relocation", map("willing", false, "cities", List.of("Pune")))),
                Arguments.of("relocation.cities[0]", map("relocation", map("willing", true, "cities", List.of("  ")))),
                Arguments.of("relocation.cities[0]", map("relocation", map("willing", true, "cities", List.of("C".repeat(101))))),
                Arguments.of("relocation.cities", map("relocation", map("willing", true, "cities", tooManyCities))),
                Arguments.of("timeZones[0]", map("timeZones", List.of("Mars/Olympus_Mons"))),
                Arguments.of("timeZones[0]", map("timeZones", List.of("+05:30"))));
    }

    @Test
    void anAnswerOfTheWrongTypeIsRefused() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        Map<String, Object> request = new LinkedHashMap<>(ANSWERS);
        request.put("authorizedCountries", "IN");

        assertThat(send(HttpMethod.PUT, ELIGIBILITY, anna, request, 400)).containsEntry("code", "INVALID_REQUEST");
    }

    /**
     * The "wrong user" test. Anna has a profile and Ben has none. Whatever Ben sends, Ben cannot read or change
     * Anna's. When Ben creates a profile, it is a new one, and Anna's stays as it was.
     */
    @Test
    void aUserCannotReadOrChangeTheProfileOfAnotherUser() {
        send(HttpMethod.POST, PROFILE, anna, ANNA, 201);
        Map<String, Object> annas = send(HttpMethod.PUT, ELIGIBILITY, anna, ANSWERS, 200);
        String annasProfile = (String) annas.get("id");
        String annasUser = (String) send(HttpMethod.GET, "/api/v1/me", anna, null, 200).get("id");
        String annasWorkspace = (String) send(HttpMethod.GET, "/api/v1/workspaces/current", anna, null, 200).get("id");
        List<String> annasData = List.of("Anna", "anna.jobs", annasProfile, annasUser, annasWorkspace);
        String wish = "?id=%s&profileId=%s&userId=%s&workspaceId=%s".formatted(
                annasProfile, annasProfile, annasUser, annasWorkspace);
        Map<String, Object> asIfAnna = new LinkedHashMap<>(ANNA);
        asIfAnna.putAll(Map.of("fullName", "Ben Example", "id", annasProfile, "workspaceId", annasWorkspace,
                "userId", annasUser));

        // Before Ben has a profile.
        Map<String, Object> nothing = sendAsBen(HttpMethod.GET, PROFILE + wish, null, 404, annasUser, annasWorkspace);
        assertThat(nothing).containsEntry("code", "PROFILE_NOT_FOUND").doesNotContainKey("fullName");
        assertThat(nothing.toString()).doesNotContain(annasData);
        assertThat(sendAsBen(HttpMethod.PUT, PROFILE + wish, asIfAnna, 404, annasUser, annasWorkspace))
                .containsEntry("code", "PROFILE_NOT_FOUND");
        assertThat(sendAsBen(HttpMethod.PUT, ELIGIBILITY + wish, ANSWERS, 404, annasUser, annasWorkspace))
                .containsEntry("code", "PROFILE_NOT_FOUND");
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(annas);

        // Ben creates a profile of Ben's own.
        Map<String, Object> bens = sendAsBen(HttpMethod.POST, PROFILE + wish, asIfAnna, 201, annasUser, annasWorkspace);
        assertThat(bens.get("id")).isNotEqualTo(annasProfile);
        assertThat(bens).containsEntry("fullName", "Ben Example").containsEntry("eligibility", null);
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(annas);

        // And changes only that one.
        Map<String, Object> changed = sendAsBen(HttpMethod.PUT, PROFILE + wish, Map.of("fullName", "Ben B."), 200,
                annasUser, annasWorkspace);
        sendAsBen(HttpMethod.PUT, ELIGIBILITY + wish, map("authorizedCountries", List.of("US"), "needsSponsorship", false,
                "relocation", map("willing", false)), 200, annasUser, annasWorkspace);
        Map<String, Object> bensNow = sendAsBen(HttpMethod.GET, PROFILE + wish, null, 200, annasUser, annasWorkspace);
        assertThat(bensNow).containsEntry("id", bens.get("id")).containsEntry("fullName", changed.get("fullName"));
        assertThat(bensNow.toString()).doesNotContain(annasProfile, annasUser, annasWorkspace, "Anna", "Bengaluru");
        assertThat(send(HttpMethod.GET, PROFILE, anna, null, 200)).isEqualTo(annas);

        // The database agrees: one profile each, in their own workspace.
        assertThat(asAdmin("""
                SELECT string_agg(p.full_name, ',') FROM cp.candidate_profiles p
                  JOIN cp.workspace_members m ON m.workspace_id = p.workspace_id
                  JOIN cp.users u ON u.id = m.user_id
                 WHERE u.clerk_user_id = ?""", ben)).isEqualTo("Ben B.");
        assertThat(asAdmin("SELECT full_name FROM cp.candidate_profiles WHERE id = ?::uuid", annasProfile))
                .isEqualTo("Anna Example");
    }

    private Map<String, Object> sendAsBen(HttpMethod method, String address, Object body, int status, String annasUser,
            String annasWorkspace) {
        RestTestClient.RequestBodySpec request = client.method(method).uri(address)
                .headers(h -> h.setBearerAuth(token(ben)))
                .header("X-User-Id", annasUser).header("X-Workspace-Id", annasWorkspace);
        return exchange(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).body(body), status);
    }

    private Map<String, Object> send(HttpMethod method, String address, String clerkUserId, Object body, int status) {
        RestTestClient.RequestBodySpec request = client.method(method).uri(address)
                .headers(h -> h.setBearerAuth(token(clerkUserId)));
        return exchange(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).body(body), status);
    }

    private static Map<String, Object> exchange(RestTestClient.RequestHeadersSpec<?> request, int status) {
        return request.exchange().expectStatus().isEqualTo(status).expectBody(MAP).returnResult().getResponseBody();
    }

    /** Only the field, once: a second message for the same field would show twice on the page. */
    private static void assertInvalid(Map<String, Object> error, String field) {
        assertThat(error).containsEntry("code", "INVALID_REQUEST");
        List<Object> fields = ((List<?>) error.get("fieldErrors")).stream().map(e -> object(e).get("field")).toList();
        assertThat(fields).containsExactly(field);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object json) {
        return (Map<String, Object>) json;
    }

    private static String token(String clerkUserId) {
        return FakeClerk.token(clerkUserId, clerkUserId.substring(5, 9) + "@example.com");
    }

    /** Like {@code Map.of}, but in this order and with empty values. */
    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private static String asAdmin(String sql, String parameter) {
        try (Connection admin = TestDatabase.admin("careerpilot"); PreparedStatement statement = admin.prepareStatement(sql)) {
            statement.setString(1, parameter);
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getString(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
