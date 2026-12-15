package com.careerpilot.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.careerpilot.BackendTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Without Clerk's public keys the backend cannot check any token. */
@BackendTest
@TestPropertySource(properties = "CLERK_ISSUER=https://clerk.invalid")
class ClerkUnreachableTests {

    @Autowired
    private RestTestClient client;

    @Test
    void noTokenIsAcceptedAndTheClientIsAskedToTryAgain() {
        String body = client.get().uri("/api/v1/me")
                .headers(headers -> headers.setBearerAuth(FakeClerk.token("user_any", "any@example.com"))).exchange()
                .expectStatus().isEqualTo(503)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("\"code\":\"SERVICE_UNAVAILABLE\"").doesNotContain("clerk", "Exception", "at org.");
    }

    @Test
    void healthStillAnswers() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }
}
