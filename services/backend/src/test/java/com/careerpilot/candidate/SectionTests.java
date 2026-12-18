package com.careerpilot.candidate;

import static com.careerpilot.candidate.TestApi.asAdmin;
import static com.careerpilot.candidate.TestApi.assertInvalid;
import static com.careerpilot.candidate.TestApi.map;
import static com.careerpilot.candidate.TestApi.rowsAsAdmin;
import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * The five sections of the profile: skills, projects, experiences, education and certifications. Each is saved,
 * read back, changed and removed, and each change adds one version of the profile. All data is made up.
 */
@BackendTest
class SectionTests {

    private static final String PROFILE = "/api/v1/candidate/profile";

    /** One section, as the tests use it. */
    record Kind(String name, String address, Map<String, Object> full, Map<String, Object> changed,
            IntFunction<Map<String, Object>> numbered, int limit) {

        @Override
        public String toString() {
            return name;
        }
    }

    static final Kind SKILLS = new Kind("skills", "/api/v1/candidate/skills",
            map("name", "Spring Boot", "proficiency", "Advanced", "yearsOfExperience", 2.5,
                    "evidence", "Built the orders API of a made-up shop"),
            map("name", "Spring Boot 3"),
            i -> map("name", "Skill " + i), 100);

    static final Kind PROJECTS = new Kind("projects", "/api/v1/candidate/projects",
            map("name", "Shop API", "description", "The REST API of a made-up shop.",
                    "personalContribution", "Wrote the order endpoints and their tests.",
                    "technologies", List.of("Java", "Spring Boot"), "url", "https://example.com/shop-api",
                    "startDate", "2024-01-15", "endDate", "2024-05-31"),
            map("name", "Shop API v2", "technologies", List.of("Kotlin")),
            i -> map("name", "Project " + i), 30);

    static final Kind EXPERIENCES = new Kind("experiences", "/api/v1/candidate/experiences",
            map("employer", "Example Pvt Ltd", "title", "Backend intern", "employmentType", "INTERNSHIP",
                    "startDate", "2024-01-01", "endDate", "2024-06-30",
                    "responsibilities", "Wrote tests for the payments API."),
            map("employer", "Example Pvt Ltd", "title", "Junior developer", "employmentType", "FULL_TIME"),
            i -> map("employer", "Employer " + i, "title", "Developer", "employmentType", "CONTRACT"), 30);

    static final Kind EDUCATION = new Kind("education", "/api/v1/candidate/education",
            map("institution", "Example Institute of Technology", "degree", "B.Tech", "discipline", "Computer Science",
                    "startDate", "2020-08-01", "endDate", "2024-05-31", "graduationYear", 2024),
            map("institution", "Example University"),
            i -> map("institution", "School " + i), 20);

    static final Kind CERTIFICATIONS = new Kind("certifications", "/api/v1/candidate/certifications",
            map("name", "Example Cloud Practitioner", "issuer", "Example Cloud", "issuedOn", "2024-03-10"),
            map("name", "Example Java Associate"),
            i -> map("name", "Certificate " + i), 30);

    static Stream<Kind> kinds() {
        return Stream.of(SKILLS, PROJECTS, EXPERIENCES, EDUCATION, CERTIFICATIONS);
    }

    private final String anna = "user_anna_" + UUID.randomUUID();
    private final TestApi api;
    private String profile;

    SectionTests(@Autowired RestTestClient client) {
        this.api = new TestApi(client);
    }

    @BeforeEach
    void createProfile() {
        profile = (String) api.send(HttpMethod.POST, PROFILE, anna, map("fullName", "Anna Example"), 201).get("id");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void eachSectionIsSavedAndReadBack(Kind kind) {
        Map<String, Object> saved = api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201);

        List<String> keys = new ArrayList<>(kind.full().keySet());
        keys.addAll(List.of("id", "origin", "factStatus"));
        assertThat(saved).containsOnlyKeys(keys).containsAllEntriesOf(kind.full())
                .containsEntry("origin", "USER").containsEntry("factStatus", "CONFIRMED");
        assertThat(api.list(kind.address(), anna)).containsExactly(saved);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void onlyTheNeededFieldsAreNeeded(Kind kind) {
        Map<String, Object> saved = api.send(HttpMethod.POST, kind.address(), anna, kind.numbered().apply(1), 201);

        assertThat(saved).isEqualTo(expected(kind, kind.numbered().apply(1), saved.get("id")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void aChangeReplacesTheRow(Kind kind) {
        Map<String, Object> saved = api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201);

        Map<String, Object> changed = api.send(HttpMethod.PUT, kind.address() + "/" + saved.get("id"), anna,
                kind.changed(), 200);

        assertThat(changed).isEqualTo(expected(kind, kind.changed(), saved.get("id")));
        assertThat(api.list(kind.address(), anna)).containsExactly(changed);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void aRowIsRemoved(Kind kind) {
        String id = (String) api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201).get("id");
        Map<String, Object> other = api.send(HttpMethod.POST, kind.address(), anna, kind.numbered().apply(1), 201);

        assertThat(api.send(HttpMethod.DELETE, kind.address() + "/" + id, anna, null, 204)).isNull();

        assertThat(api.list(kind.address(), anna)).containsExactly(other);
        assertThat(api.send(HttpMethod.DELETE, kind.address() + "/" + id, anna, null, 404))
                .containsEntry("code", "PROFILE_ITEM_NOT_FOUND");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void eachChangeAddsOneVersion(Kind kind) {
        String id = (String) api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201).get("id");
        api.send(HttpMethod.PUT, kind.address() + "/" + id, anna, kind.changed(), 200);
        api.send(HttpMethod.PUT, kind.address() + "/" + id, anna, kind.changed(), 200);   // the same again: no change
        api.send(HttpMethod.DELETE, kind.address() + "/" + id, anna, null, 204);

        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 4);
        assertThat(rowsAsAdmin("""
                SELECT concat(v.profile_version, ':', jsonb_array_length(v.snapshot->CAST(? AS text)), ':',
                              v.snapshot->CAST(? AS text)->0->>'id')
                  FROM cp.candidate_profile_versions v WHERE v.profile_id = ?::uuid ORDER BY v.profile_version""",
                kind.name(), kind.name(), profile))
                .containsExactly("1:0:", "2:1:" + id, "3:1:" + id, "4:0:");
    }

    /** The profile is checked first: a candidate without one gets the same answer at every address. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void nothingCanBeSavedBeforeTheProfile(Kind kind) {
        String ben = "user_ben_" + UUID.randomUUID();
        String address = kind.address() + "/" + UUID.randomUUID();

        for (Map<String, Object> answer : List.of(
                api.send(HttpMethod.GET, kind.address(), ben, null, 404),
                api.send(HttpMethod.POST, kind.address(), ben, kind.full(), 404),
                api.send(HttpMethod.PUT, address, ben, kind.full(), 404),
                api.send(HttpMethod.DELETE, address, ben, null, 404))) {
            assertThat(answer).containsEntry("code", "PROFILE_NOT_FOUND");
        }
        api.send(HttpMethod.GET, PROFILE, ben, null, 404);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void anIdThatIsNotInTheProfileIsNotFoundAndChangesNothing(Kind kind) {
        api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201);
        String address = kind.address() + "/" + UUID.randomUUID();

        assertThat(api.send(HttpMethod.PUT, address, anna, kind.changed(), 404)).containsEntry("code", "PROFILE_ITEM_NOT_FOUND")
                .containsEntry("message", "We could not find this in your profile.");
        assertThat(api.send(HttpMethod.DELETE, address, anna, null, 404)).containsEntry("code", "PROFILE_ITEM_NOT_FOUND");
        assertThat(api.send(HttpMethod.PUT, kind.address() + "/not-an-id", anna, kind.changed(), 400))
                .containsEntry("code", "INVALID_REQUEST");
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 2);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void fieldsThatTheCandidateCannotTypeAreIgnored(Kind kind) {
        String someId = UUID.randomUUID().toString();
        Map<String, Object> request = new LinkedHashMap<>(kind.full());
        request.putAll(map("id", someId, "origin", "RESUME", "factStatus", "EXTRACTED", "profileId", someId,
                "workspaceId", someId));

        Map<String, Object> saved = api.send(HttpMethod.POST, kind.address(), anna, request, 201);

        assertThat(saved).doesNotContainEntry("id", someId).containsEntry("origin", "USER")
                .containsEntry("factStatus", "CONFIRMED").doesNotContainKeys("profileId", "workspaceId");
        assertThat(api.send(HttpMethod.PUT, kind.address() + "/" + saved.get("id"), anna, request, 200)).isEqualTo(saved);
    }

    /** Each section has a limit, so each copy in the history stays small. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void aSectionIsFullAtItsLimit(Kind kind) {
        for (int i = 1; i <= kind.limit(); i++) {
            api.send(HttpMethod.POST, kind.address(), anna, kind.numbered().apply(i), 201);
        }

        Map<String, Object> full = api.send(HttpMethod.POST, kind.address(), anna, kind.numbered().apply(0), 409);

        assertThat(full).containsEntry("code", "SECTION_FULL");
        assertThat((String) full.get("message")).startsWith("You can save at most " + kind.limit() + " ");
        assertThat(api.list(kind.address(), anna)).hasSize(kind.limit());
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", kind.limit() + 1);
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("wrongInput")
    void wrongInputIsRefusedAndChangesNothing(Kind kind, String field, Map<String, Object> change) {
        Map<String, Object> request = new LinkedHashMap<>(kind.full());
        request.putAll(change);

        assertInvalid(api.send(HttpMethod.POST, kind.address(), anna, request, 400), field);
        assertThat(api.list(kind.address(), anna)).isEmpty();

        Map<String, Object> saved = api.send(HttpMethod.POST, kind.address(), anna, kind.full(), 201);
        assertInvalid(api.send(HttpMethod.PUT, kind.address() + "/" + saved.get("id"), anna, request, 400), field);
        assertThat(api.list(kind.address(), anna)).containsExactly(saved);
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 2);
    }

    static Stream<Arguments> wrongInput() {
        String tomorrow = LocalDate.now().plusDays(1).toString();
        List<String> tooMany = IntStream.rangeClosed(1, 31).mapToObj(i -> "Tool " + i).toList();
        return Stream.of(
                Arguments.of(SKILLS, "name", map("name", null)),
                Arguments.of(SKILLS, "name", map("name", "  ")),
                Arguments.of(SKILLS, "name", map("name", "N".repeat(101))),
                Arguments.of(SKILLS, "proficiency", map("proficiency", "P".repeat(51))),
                Arguments.of(SKILLS, "yearsOfExperience", map("yearsOfExperience", -1)),
                Arguments.of(SKILLS, "yearsOfExperience", map("yearsOfExperience", 60.5)),
                Arguments.of(SKILLS, "yearsOfExperience", map("yearsOfExperience", 2.55)),
                Arguments.of(SKILLS, "evidence", map("evidence", "E".repeat(1001))),
                Arguments.of(PROJECTS, "name", map("name", "")),
                Arguments.of(PROJECTS, "description", map("description", "D".repeat(4001))),
                Arguments.of(PROJECTS, "personalContribution", map("personalContribution", "C".repeat(4001))),
                Arguments.of(PROJECTS, "technologies", map("technologies", tooMany)),
                Arguments.of(PROJECTS, "technologies[1]", map("technologies", List.of("Java", " "))),
                Arguments.of(PROJECTS, "technologies[0]", map("technologies", List.of("T".repeat(51)))),
                Arguments.of(PROJECTS, "url", map("url", "ftp://example.com/shop")),
                Arguments.of(PROJECTS, "url", map("url", "example.com")),
                Arguments.of(PROJECTS, "url", map("url", "https://example.com/" + "u".repeat(481))),
                Arguments.of(PROJECTS, "endDate", map("startDate", "2024-05-01", "endDate", "2024-04-30")),
                Arguments.of(EXPERIENCES, "employer", map("employer", " ")),
                Arguments.of(EXPERIENCES, "employer", map("employer", "E".repeat(201))),
                Arguments.of(EXPERIENCES, "title", map("title", null)),
                Arguments.of(EXPERIENCES, "employmentType", map("employmentType", null)),
                Arguments.of(EXPERIENCES, "employmentType", map("employmentType", "SOMETIMES")),
                Arguments.of(EXPERIENCES, "endDate", map("endDate", "2023-12-31")),
                Arguments.of(EXPERIENCES, "responsibilities", map("responsibilities", "R".repeat(4001))),
                Arguments.of(EDUCATION, "institution", map("institution", null)),
                Arguments.of(EDUCATION, "degree", map("degree", "D".repeat(201))),
                Arguments.of(EDUCATION, "discipline", map("discipline", "D".repeat(201))),
                Arguments.of(EDUCATION, "graduationYear", map("graduationYear", 1949)),
                Arguments.of(EDUCATION, "graduationYear", map("graduationYear", 2101)),
                Arguments.of(EDUCATION, "endDate", map("startDate", "2024-08-01")),
                Arguments.of(CERTIFICATIONS, "name", map("name", "\t")),
                Arguments.of(CERTIFICATIONS, "issuer", map("issuer", "I".repeat(201))),
                Arguments.of(CERTIFICATIONS, "issuedOn", map("issuedOn", tomorrow)));
    }

    @Test
    void aValueOfTheWrongTypeIsRefused() {
        assertThat(api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", "Java", "yearsOfExperience", "two"), 400))
                .containsEntry("code", "INVALID_REQUEST");
        Map<String, Object> project = new LinkedHashMap<>(PROJECTS.full());
        project.put("startDate", "2024-02-30");
        assertThat(api.send(HttpMethod.POST, PROJECTS.address(), anna, project, 400)).containsEntry("code", "INVALID_REQUEST");
        project.put("startDate", "2024-02-01");
        project.put("technologies", "Java");
        assertThat(api.send(HttpMethod.POST, PROJECTS.address(), anna, project, 400)).containsEntry("code", "INVALID_REQUEST");
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 1);
    }

    @Test
    void whatTheCandidateTypedIsTidied() {
        assertThat(api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", " Java\n", "proficiency", "  ",
                "evidence", " Used in the shop API "), 201))
                .containsEntry("name", "Java").containsEntry("proficiency", null).containsEntry("evidence", "Used in the shop API");
        assertThat(api.send(HttpMethod.POST, PROJECTS.address(), anna, map("name", "Shop API",
                "technologies", List.of(" Java", "Java", "Spring Boot "), "url", " https://example.com/shop "), 201))
                .containsEntry("technologies", List.of("Java", "Spring Boot")).containsEntry("url", "https://example.com/shop");
        assertThat(api.send(HttpMethod.POST, EXPERIENCES.address(), anna, map("employer", "Example Pvt Ltd",
                "title", " Developer ", "employmentType", " full_time "), 201))
                .containsEntry("title", "Developer").containsEntry("employmentType", "FULL_TIME");
    }

    /** "Java" and "java" are one skill. A skill keeps its own name when it is changed. */
    @Test
    void aSkillIsSavedOnce() {
        Map<String, Object> java = api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", "Java"), 201);
        String sql = (String) api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", "SQL"), 201).get("id");

        assertThat(api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", " java "), 409))
                .containsEntry("code", "SKILL_EXISTS");
        assertThat(api.send(HttpMethod.PUT, SKILLS.address() + "/" + sql, anna, map("name", "JAVA"), 409))
                .containsEntry("code", "SKILL_EXISTS");
        assertThat(api.send(HttpMethod.PUT, SKILLS.address() + "/" + java.get("id"), anna,
                map("name", "java", "proficiency", "Good"), 200))
                .containsEntry("name", "java").containsEntry("proficiency", "Good");
        assertThat(api.list(SKILLS.address(), anna)).extracting(skill -> skill.get("name")).containsExactly("java", "SQL");
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 4);
    }

    @Test
    void skillsAreSortedByName() {
        for (String name : List.of("spring Boot", "Docker", "Java", "aws")) {
            api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", name), 201);
        }

        assertThat(api.list(SKILLS.address(), anna)).extracting(skill -> skill.get("name"))
                .containsExactly("aws", "Docker", "Java", "spring Boot");
    }

    /** A double click on "Add" sends the same skill twice. */
    @Test
    void theSameSkillAddedManyTimesAtOnceIsSavedOnce() throws Exception {
        assertThat(atOnce(IntStream.range(0, 8).mapToObj(i -> map("name", "Java")).toList()))
                .containsExactlyInAnyOrder(201, 409, 409, 409, 409, 409, 409, 409);
        assertThat(api.list(SKILLS.address(), anna)).hasSize(1);
        assertThat(versions()).containsExactly("1", "2");
    }

    @Test
    void manySkillsAddedAtOnceGetOneVersionEach() throws Exception {
        assertThat(atOnce(IntStream.range(0, 8).mapToObj(i -> map("name", "Skill " + i)).toList()))
                .containsOnly(201).hasSize(8);
        assertThat(versions()).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9");
        assertThat(rowsAsAdmin("""
                SELECT jsonb_array_length(v.snapshot->'skills')::text FROM cp.candidate_profile_versions v
                 WHERE v.profile_id = ?::uuid ORDER BY v.profile_version""", profile))
                .containsExactly("0", "1", "2", "3", "4", "5", "6", "7", "8");
    }

    /**
     * Months of employment only (amendment, section 9.2): each confirmed job with a start date counts, once where
     * jobs overlap. Projects, jobs without a start date and jobs that have not started do not count.
     */
    @Test
    void theMonthsOfExperienceComeFromTheJobs() {
        String first = addJob("2024-01-01", "2024-06-30", "FULL_TIME");
        assertThat(experienceMonths()).isEqualTo(6);

        String overlapping = addJob("2024-04-01", "2024-09-30", "PART_TIME");
        assertThat(experienceMonths()).as("January to September 2024").isEqualTo(9);

        api.send(HttpMethod.POST, PROJECTS.address(), anna, PROJECTS.full(), 201);
        api.send(HttpMethod.POST, PROJECTS.address(), anna, map("name", "Long project", "startDate", "2019-01-01",
                "endDate", "2023-12-31"), 201);
        addJob(null, "2023-12-31", "CONTRACT");
        addJob(LocalDate.now().plusMonths(1).toString(), null, "FULL_TIME");
        assertThat(experienceMonths()).as("still January to September 2024").isEqualTo(9);

        addJob("2022-01-01", "2022-03-31", "INTERNSHIP");
        addJob("2024-10-01", "2024-12-31", "FREELANCE");
        assertThat(experienceMonths()).as("all of 2024, and three months of 2022").isEqualTo(15);

        api.send(HttpMethod.DELETE, EXPERIENCES.address() + "/" + overlapping, anna, null, 204);
        assertThat(experienceMonths()).as("without April to September").isEqualTo(12);

        Map<String, Object> shorter = new LinkedHashMap<>(EXPERIENCES.changed());
        shorter.putAll(map("startDate", "2024-01-01", "endDate", "2024-01-31"));
        api.send(HttpMethod.PUT, EXPERIENCES.address() + "/" + first, anna, shorter, 200);
        assertThat(experienceMonths()).as("January, October to December 2024, and 2022").isEqualTo(7);
    }

    /** A job that has not ended counts until today. */
    @Test
    void aCurrentJobCountsUntilToday() {
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusMonths(5).withDayOfMonth(1);
        addJob(start.toString(), null, "FULL_TIME");
        addJob(today.minusYears(2).toString(), today.minusYears(2).plusMonths(3).minusDays(1).toString(), "CONTRACT");
        addJob(today.minusYears(3).toString(), today.plusYears(1).toString(), "PART_TIME");

        long months = Period.between(today.minusYears(3), today.plusDays(1)).toTotalMonths();
        assertThat(experienceMonths()).isBetween((int) months - 1, (int) months);
        assertThat(api.send(HttpMethod.GET, PROFILE, anna, null, 200)).containsEntry("version", 4);
    }

    /**
     * Facts read from a resume are {@code EXTRACTED} until the candidate changes or confirms them. Only confirmed
     * jobs count towards the months of experience (amendment, section 9.1).
     */
    @Test
    void aFactFromAResumeIsConfirmedWhenTheCandidateChangesIt() {
        String skill = asAdmin("""
                INSERT INTO cp.candidate_skills (workspace_id, profile_id, skill_name, origin, fact_status)
                SELECT workspace_id, id, 'Java', 'RESUME', 'EXTRACTED' FROM cp.candidate_profiles WHERE id = ?::uuid
                RETURNING id""", profile);
        String job = asAdmin("""
                INSERT INTO cp.candidate_experiences
                       (workspace_id, profile_id, employer, title, employment_type, start_date, end_date, origin, fact_status)
                SELECT workspace_id, id, 'Example Pvt Ltd', 'Developer', 'FULL_TIME', '2023-01-01', '2023-12-31',
                       'RESUME', 'EXTRACTED'
                  FROM cp.candidate_profiles WHERE id = ?::uuid
                RETURNING id""", profile);

        assertThat(api.list(SKILLS.address(), anna)).singleElement()
                .satisfies(java -> assertThat(java).containsEntry("origin", "RESUME").containsEntry("factStatus", "EXTRACTED"));
        api.send(HttpMethod.POST, SKILLS.address(), anna, map("name", "SQL"), 201);
        assertThat(experienceMonths()).as("an extracted job does not count").isZero();

        assertThat(api.send(HttpMethod.PUT, SKILLS.address() + "/" + skill, anna, map("name", "Java"), 200))
                .containsEntry("origin", "RESUME").containsEntry("factStatus", "CONFIRMED");
        api.send(HttpMethod.PUT, EXPERIENCES.address() + "/" + job, anna, map("employer", "Example Pvt Ltd",
                "title", "Developer", "employmentType", "FULL_TIME", "startDate", "2023-01-01", "endDate", "2023-12-31"), 200);
        assertThat(experienceMonths()).as("the confirmed job counts").isEqualTo(12);
    }

    /** What a row should be after {@code request} was saved: every field it left out is "not given". */
    private static Map<String, Object> expected(Kind kind, Map<String, Object> request, Object id) {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("id", id);
        for (String key : kind.full().keySet()) {
            expected.put(key, key.equals("technologies") ? List.of() : null);
        }
        expected.putAll(request);
        expected.put("origin", "USER");
        expected.put("factStatus", "CONFIRMED");
        return expected;
    }

    private List<Integer> atOnce(List<Map<String, Object>> skills) throws Exception {
        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(skills.size())) {
            for (Map<String, Object> skill : skills) {
                answers.add(threads.submit(() -> api.status(HttpMethod.POST, SKILLS.address(), anna, skill)));
            }
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> answer : answers) {
            statuses.add(answer.get());
        }
        return statuses;
    }

    private String addJob(String start, String end, String type) {
        return (String) api.send(HttpMethod.POST, EXPERIENCES.address(), anna, map("employer", "Example Pvt Ltd",
                "title", "Developer", "employmentType", type, "startDate", start, "endDate", end), 201).get("id");
    }

    private int experienceMonths() {
        return (Integer) api.send(HttpMethod.GET, PROFILE, anna, null, 200).get("experienceMonths");
    }

    private List<String> versions() {
        return rowsAsAdmin("""
                SELECT profile_version::text FROM cp.candidate_profile_versions
                 WHERE profile_id = ?::uuid ORDER BY profile_version""", profile);
    }
}
