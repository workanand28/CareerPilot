package com.careerpilot.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;

import com.careerpilot.BackendTest;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Instant;
import java.util.Date;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Which tokens and which websites the backend accepts. */
@BackendTest
class SignInTests {

    @Autowired
    private RestTestClient client;

    @Test
    void aTokenForOurWebsiteIsAccepted() {
        getMe(FakeClerk.token(claims -> { })).expectStatus().isOk();
    }

    /** Clerk leaves "azp" out when the browser hides the website, and says to accept the token. */
    @Test
    void aTokenWithoutAWebsiteIsAccepted() {
        getMe(FakeClerk.token(claims -> claims.claim("azp", null))).expectStatus().isOk();
    }

    @ParameterizedTest
    @MethodSource("badTokens")
    void aBadTokenIsRefused(String token) {
        String body = getMe(token).expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("\"code\":\"UNAUTHENTICATED\"").doesNotContain("evil", "expired", "pending");
    }

    static Stream<Named<String>> badTokens() throws JOSEException, ParseException {
        Instant now = Instant.now();
        String good = FakeClerk.token(claims -> { });
        JWTClaimsSet goodClaims = SignedJWT.parse(good).getJWTClaimsSet();

        // Signed with our public key as if it were a password. It must not count as a signature.
        SignedJWT signedWithPublicKey = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(FakeClerk.KEY.getKeyID()).build(), goodClaims);
        signedWithPublicKey.sign(new MACSigner(FakeClerk.KEY.toRSAPublicKey().getEncoded()));

        String otherUser = FakeClerk.token("user_other", "other@example.com");
        String changedContent = good.split("\\.")[0] + "." + otherUser.split("\\.")[1] + "." + good.split("\\.")[2];

        return Stream.of(
                named("not a token", "some.fake.token"),
                named("expired", FakeClerk.token(c -> c.expirationTime(Date.from(now.minusSeconds(120))))),
                named("not valid yet", FakeClerk.token(c -> c.notBeforeTime(Date.from(now.plusSeconds(300))))),
                named("from another Clerk application", FakeClerk.token(c -> c.issuer("https://evil.clerk.example"))),
                named("without an issuer", FakeClerk.token(c -> c.issuer(null))),
                named("signed with another key", FakeClerk.token(FakeClerk.newKey(), c -> { })),
                named("without a signature", new PlainJWT(goodClaims).serialize()),
                named("signed with the public key", signedWithPublicKey.serialize()),
                named("with the content of another user", changedContent),
                named("for another website", FakeClerk.token(c -> c.claim("azp", "https://evil.example"))),
                named("for a website that only starts like ours",
                        FakeClerk.token(c -> c.claim("azp", FakeClerk.WEBSITE + ".evil.example"))),
                named("sign-in not complete", FakeClerk.token(c -> c.claim("sts", "pending"))));
    }

    @Test
    void ourWebsiteMayCallFromABrowser() {
        client.method(HttpMethod.OPTIONS).uri("/api/v1/me").header("Origin", FakeClerk.WEBSITE)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization").exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", FakeClerk.WEBSITE)
                .expectHeader().valueEquals("Access-Control-Allow-Headers", "authorization")
                .expectHeader().doesNotExist("Access-Control-Allow-Credentials");
    }

    /** Otherwise the website would see a network error instead of "sign in again". */
    @Test
    void ourWebsiteCanReadAnErrorAndItsTraceId() {
        client.get().uri("/api/v1/me").header("Origin", FakeClerk.WEBSITE).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", FakeClerk.WEBSITE)
                .expectHeader().valueEquals("Access-Control-Expose-Headers", "X-Trace-Id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example", "https://website.example.evil.example", "http://website.example", "null"})
    void anotherWebsiteIsRefusedEvenWithAGoodToken(String origin) {
        client.method(HttpMethod.OPTIONS).uri("/api/v1/me").header("Origin", origin)
                .header("Access-Control-Request-Method", "GET").exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist("Access-Control-Allow-Origin");

        client.get().uri("/api/v1/me").header("Origin", origin)
                .headers(headers -> headers.setBearerAuth(FakeClerk.token(claims -> { }))).exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist("Access-Control-Allow-Origin");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "*", "https://*.example", "https://website.example/", "website.example"})
    void theBackendDoesNotStartWithAWrongWebsiteAddress(String address) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(Settings.class)
                .withPropertyValues("careerpilot.website.origins=" + address)
                .run(context -> assertThat(context).hasFailed());
    }

    private RestTestClient.ResponseSpec getMe(String token) {
        return client.get().uri("/api/v1/me").headers(headers -> headers.setBearerAuth(token)).exchange();
    }

    @EnableConfigurationProperties(WebsiteSettings.class)
    static class Settings {
    }
}
