package com.careerpilot.security;

import com.careerpilot.BackendTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Which addresses answer without a token. Runs against a real server. */
@BackendTest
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
        "/", "/api/v1/me", "/api/v1/workspaces/current", "/does-not-exist", "/error", "/login", "/logout", "/favicon.ico",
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
}
