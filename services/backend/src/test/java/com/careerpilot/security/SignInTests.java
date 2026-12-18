package com.careerpilot.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;

import com.careerpilot.BackendTest;
import com.careerpilot.database.TestDatabase;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Which tokens and which websites the backend accepts. */
@BackendTest
class SignInTests {

    @Autowired
    private RestTestClient client;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping controllers;

    @Test
    void aTokenForOurWebsiteIsAccepted() {
        getMe(FakeClerk.token(claims -> { })).expectStatus().isOk();
    }

    /** Clerk leaves "azp" out when the browser hides the website, and says to accept the token. */
    @Test
    void aTokenWithoutAWebsiteIsAccepted() {
        getMe(FakeClerk.token(claims -> claims.claim("azp", null))).expectStatus().isOk();
    }

    /** At every address of the API, so that a new endpoint cannot forget it. */
    @ParameterizedTest
    @MethodSource("badTokens")
    void aBadTokenIsRefused(String token) {
        List<Request> addresses = everyAddress();
        assertThat(addresses).extracting(Request::path).contains("/api/v1/me", "/api/v1/workspaces/current");

        for (Request address : addresses) {
            String body = client.method(address.method()).uri(address.path())
                    .headers(headers -> headers.setBearerAuth(token)).exchange()
                    .expectStatus().isUnauthorized()
                    .expectHeader().valueEquals("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                    .expectBody(String.class).returnResult().getResponseBody();

            assertThat(body).as(address.toString())
                    .contains("\"code\":\"UNAUTHENTICATED\"").doesNotContain("evil", "expired", "pending");
        }
    }

    /** Refused before the backend looks for the user, so a fake token cannot create an account. */
    @Test
    void aRefusedTokenCreatesNoAccountAndDoesNotAskClerk() throws SQLException {
        String newUser = "user_refused_" + UUID.randomUUID();
        Instant now = Instant.now();
        // Without the claim "email", an accepted token would make the backend ask Clerk for the address.
        Consumer<JWTClaimsSet.Builder> newUserWithoutEmail = claims -> claims.subject(newUser).claim("email", null);

        for (String token : List.of(
                FakeClerk.token(newUserWithoutEmail.andThen(c -> c.expirationTime(Date.from(now.minusSeconds(120))))),
                FakeClerk.token(FakeClerk.newKey(), newUserWithoutEmail),
                FakeClerk.token(newUserWithoutEmail.andThen(c -> c.claim("azp", "https://evil.example"))),
                FakeClerk.token(newUserWithoutEmail.andThen(c -> c.claim("sts", "pending"))))) {
            getMe(token).expectStatus().isUnauthorized();
        }

        assertThat(FakeClerk.requestsFor(newUser)).as("questions to Clerk").isZero();
        try (Connection admin = TestDatabase.admin("careerpilot");
                PreparedStatement users = admin.prepareStatement("SELECT count(*) FROM cp.users WHERE clerk_user_id = ?")) {
            users.setString(1, newUser);
            try (ResultSet result = users.executeQuery()) {
                result.next();
                assertThat(result.getInt(1)).as("accounts").isZero();
            }
        }
    }

    /** A browser sends Clerk's cookie by itself, also to a page of another website. So only the header counts. */
    @Test
    void aGoodTokenCountsOnlyInTheAuthorizationHeader() {
        String token = FakeClerk.token(claims -> { });

        client.get().uri("/api/v1/me?access_token=" + token).exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/me").header(HttpHeaders.COOKIE, "__session=" + token).exchange()
                .expectStatus().isUnauthorized();
        client.get().uri("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Basic " + token).exchange()
                .expectStatus().isUnauthorized();
        client.get().uri("/api/v1/me").header(HttpHeaders.AUTHORIZATION, token).exchange()
                .expectStatus().isUnauthorized();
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
                named("empty", ""),
                named("not a token", "some.fake.token"),
                named("expired", FakeClerk.token(c -> c.expirationTime(Date.from(now.minusSeconds(120))))),
                named("without an expiry", FakeClerk.token(c -> c.expirationTime(null))),
                named("not valid yet", FakeClerk.token(c -> c.notBeforeTime(Date.from(now.plusSeconds(300))))),
                named("without a user", FakeClerk.token(c -> c.subject(null))),
                named("with an empty user", FakeClerk.token(c -> c.subject(" "))),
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

    /** Every address that a controller answers, with a made-up id for each {variable}, and one that does not exist. */
    private List<Request> everyAddress() {
        List<Request> requests = new ArrayList<>();
        for (RequestMappingInfo mapping : controllers.getHandlerMethods().keySet()) {
            Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
            for (String pattern : mapping.getPatternValues()) {
                String path = pattern.replaceAll("\\{[^}]*}", UUID.randomUUID().toString());
                for (RequestMethod method : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
                    requests.add(new Request(HttpMethod.valueOf(method.name()), path));
                }
            }
        }
        requests.add(new Request(HttpMethod.GET, "/api/v1/does-not-exist"));
        return requests;
    }

    private record Request(HttpMethod method, String path) {

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    @EnableConfigurationProperties(WebsiteSettings.class)
    static class Settings {
    }
}
