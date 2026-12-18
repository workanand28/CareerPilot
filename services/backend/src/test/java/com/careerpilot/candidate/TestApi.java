package com.careerpilot.candidate;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.database.TestDatabase;
import com.careerpilot.security.FakeClerk;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** For the tests of the profile: sends requests as a made-up user, and reads the database as its owner. */
final class TestApi {

    static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {
    };
    static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {
    };

    private final RestTestClient client;

    TestApi(RestTestClient client) {
        this.client = client;
    }

    /** The answer, after checking its status. {@code null} when it has no body. */
    Map<String, Object> send(HttpMethod method, String address, String clerkUserId, Object body, int status) {
        return exchange(request(method, address, clerkUserId, body), status);
    }

    /** As {@link #send}, with another user's ids in the headers. The backend must ignore them. */
    Map<String, Object> sendWithIds(HttpMethod method, String address, String clerkUserId, Object body, int status,
            String userId, String workspaceId) {
        return exchange(request(method, address, clerkUserId, body)
                .header("X-User-Id", userId).header("X-Workspace-Id", workspaceId), status);
    }

    /** A {@code GET} that answers a list, with status 200. */
    List<Map<String, Object>> list(String address, String clerkUserId) {
        return request(HttpMethod.GET, address, clerkUserId, null).exchange()
                .expectStatus().isOk().expectBody(LIST).returnResult().getResponseBody();
    }

    /** Only the status, for requests sent at the same time. */
    int status(HttpMethod method, String address, String clerkUserId, Object body) {
        return request(method, address, clerkUserId, body).exchange().returnResult().getStatus().value();
    }

    private RestTestClient.RequestHeadersSpec<?> request(HttpMethod method, String address, String clerkUserId,
            Object body) {
        RestTestClient.RequestBodySpec request = client.method(method).uri(address)
                .headers(h -> h.setBearerAuth(token(clerkUserId)));
        return body == null ? request : request.contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static Map<String, Object> exchange(RestTestClient.RequestHeadersSpec<?> request, int status) {
        return request.exchange().expectStatus().isEqualTo(status).expectBody(MAP).returnResult().getResponseBody();
    }

    static String token(String clerkUserId) {
        return FakeClerk.token(clerkUserId, clerkUserId.substring(5, 9) + "@example.com");
    }

    /** Only the field, once: a second message for the same field would show twice on the page. */
    static void assertInvalid(Map<String, Object> error, String field) {
        assertThat(error).containsEntry("code", "INVALID_REQUEST");
        List<Object> fields = ((List<?>) error.get("fieldErrors")).stream().map(e -> object(e).get("field")).toList();
        assertThat(fields).containsExactly(field);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object json) {
        return (Map<String, Object>) json;
    }

    /** Like {@code Map.of}, but in this order and with empty values. */
    static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    /** The first column of the only row. */
    static String asAdmin(String sql, Object... parameters) {
        List<String> rows = rowsAsAdmin(sql, parameters);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    /** The first column of each row. */
    static List<String> rowsAsAdmin(String sql, Object... parameters) {
        try (Connection admin = TestDatabase.admin("careerpilot"); PreparedStatement statement = admin.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            List<String> rows = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(result.getString(1));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
