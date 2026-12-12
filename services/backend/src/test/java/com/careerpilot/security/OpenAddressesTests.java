package com.careerpilot.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Which addresses answer without a token. Runs against a real server. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("test")
class OpenAddressesTests {

    @Autowired
    private RestTestClient client;

    @Test
    void healthIsOpenAndShowsNoDetails() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.components").doesNotExist()
                .jsonPath("$.details").doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/", "/api/v1/me", "/does-not-exist", "/error", "/login", "/logout", "/favicon.ico",
        "/actuator", "/actuator/env", "/actuator/health/liveness", "/.well-known/oauth-protected-resource"
    })
    void everyOtherAddressNeedsAToken(String address) {
        client.get().uri(address).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer")
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void writingNeedsATokenToo() {
        client.post().uri("/api/v1/candidate/profile").exchange().expectStatus().isUnauthorized();
        client.delete().uri("/api/v1/account").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void whenTheSignInServiceCannotBeReachedNoTokenIsAccepted() {
        String body = client.get().uri("/api/v1/me").header("Authorization", "Bearer some.fake.token").exchange()
                .expectStatus().isEqualTo(500)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("\"code\":\"INTERNAL_ERROR\"").doesNotContain("clerk", "Exception", "at org.");
    }
}
