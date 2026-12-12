package com.careerpilot.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.common.error.ErrorFormatTests.FailingController;
import com.careerpilot.common.error.ErrorFormatTests.TestSignIn;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Every error has the same six fields and shows nothing internal. Runs against a real server. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("test")
@Import({FailingController.class, TestSignIn.class})
class ErrorFormatTests {

    private static final String SECRET = "db-password-123";

    @Autowired
    private RestTestClient client;

    @Test
    void everyErrorHasTheAgreedFields() {
        Map<String, Object> error = get("/test/missing", 404);

        assertThat(error).containsOnlyKeys("timestamp", "status", "code", "message", "traceId", "fieldErrors");
        assertThat(error).containsEntry("status", 404).containsEntry("code", "NOT_FOUND");
        assertThat(error).containsEntry("fieldErrors", List.of());
        assertThat((String) error.get("timestamp")).endsWith("Z");
        assertThat(Instant.parse((String) error.get("timestamp"))).isBefore(Instant.now().plusSeconds(5));
    }

    @Test
    void theTraceIdIsNewForEachRequestAndIgnoresTheClient() {
        var first = client.get().uri("/test/missing").headers(h -> h.setBearerAuth("good"))
                .header("X-Trace-Id", "chosen-by-the-client").exchange()
                .expectBody(Map.class).returnResult();
        String firstId = (String) first.getResponseBody().get("traceId");

        assertThat(firstId).matches("[0-9a-f]{32}");
        assertThat(first.getResponseHeaders().get("X-Trace-Id")).containsExactly(firstId);
        assertThat(get("/test/missing", 404).get("traceId")).isNotEqualTo(firstId);
    }

    @Test
    void aRefusedTokenIsUnauthenticatedWithoutAReason() {
        String body = client.get().uri("/test/missing").headers(h -> h.setBearerAuth("expired")).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("UNAUTHENTICATED").doesNotContain(SECRET);
    }

    @Test
    void invalidFieldsAreListed() {
        Map<String, Object> error = post("{\"name\": \" \"}", 400);

        assertThat(error).containsEntry("code", "INVALID_REQUEST");
        assertThat(error).containsEntry("fieldErrors", List.of(Map.of("field", "name", "message", "must not be blank")));
    }

    @Test
    void invalidParametersAreListed() {
        assertThat(get("/test/page?size=500", 400)).containsEntry(
                "fieldErrors", List.of(Map.of("field", "size", "message", "must be less than or equal to 100")));
    }

    @Test
    void aFieldOfTheWrongTypeDoesNotNameJavaClasses() {
        assertThat(get("/test/filter?minimum=abc", 400)).containsEntry(
                "fieldErrors", List.of(Map.of("field", "minimum", "message", "has the wrong type")));
    }

    @Test
    void springsOwnErrorsUseTheSameFormat() {
        assertThat(post("{not json", 400)).containsEntry("code", "INVALID_REQUEST");
        assertThat(get("/test/jobs/not-a-number", 400)).containsEntry("code", "INVALID_REQUEST");
        assertThat(get("/test/create", 405)).containsEntry("code", "METHOD_NOT_ALLOWED");
    }

    @Test
    void aBusinessRuleKeepsItsCodeAndMessage() {
        assertThat(get("/test/rule", 403))
                .containsEntry("code", "FORBIDDEN").containsEntry("message", "Confirm your profile first.");
    }

    @Test
    void accessDeniedInAControllerIsForbiddenAndNotAServerError() {
        assertThat(get("/test/denied", 403)).containsEntry("code", "FORBIDDEN");
    }

    @Test
    void anUnexpectedErrorShowsNothingInternal() {
        Map<String, Object> error = get("/test/crash", 500);

        assertThat(error).containsEntry("code", "INTERNAL_ERROR");
        assertThat(error.toString()).doesNotContain(SECRET, "Exception", "com.careerpilot");
    }

    @Test
    void aBrowserGetsTheSameFormat() {
        client.get().uri("/test/crash").headers(h -> h.setBearerAuth("good")).accept(MediaType.TEXT_HTML).exchange()
                .expectStatus().isEqualTo(500)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("INTERNAL_ERROR");
    }

    private Map<String, Object> get(String uri, int status) {
        return read(client.get().uri(uri).headers(h -> h.setBearerAuth("good")).exchange(), status);
    }

    private Map<String, Object> post(String json, int status) {
        return read(client.post().uri("/test/create").headers(h -> h.setBearerAuth("good"))
                .contentType(MediaType.APPLICATION_JSON).body(json).exchange(), status);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(RestTestClient.ResponseSpec response, int status) {
        return response.expectStatus().isEqualTo(status)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody(Map.class).returnResult().getResponseBody();
    }

    @RestController
    @RequestMapping("/test")
    static class FailingController {

        record Create(@NotBlank String name) {
        }

        record Filter(Integer minimum) {
        }

        @PostMapping("/create")
        void create(@Validated @RequestBody Create body) {
        }

        @GetMapping("/page")
        void page(@RequestParam @Max(100) int size) {
        }

        @GetMapping("/filter")
        void filter(@Validated Filter filter) {
        }

        @GetMapping("/jobs/{id}")
        void job(@PathVariable long id) {
        }

        @GetMapping("/rule")
        void rule() {
            throw new ApiException(ErrorCode.FORBIDDEN, "Confirm your profile first.");
        }

        @GetMapping("/denied")
        void denied() {
            throw new AccessDeniedException(SECRET);
        }

        @GetMapping("/crash")
        void crash() {
            throw new IllegalStateException("cannot connect with " + SECRET);
        }
    }

    /** Accepts only the token "good". Real Clerk tokens are tested when they are added, on Day 5. */
    @TestConfiguration
    static class TestSignIn {

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                if (!token.equals("good")) {
                    throw new BadJwtException("refused because of " + SECRET);
                }
                return Jwt.withTokenValue(token).header("alg", "none").subject("user_test").build();
            };
        }
    }
}
