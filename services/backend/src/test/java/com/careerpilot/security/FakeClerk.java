package com.careerpilot.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * Stands in for Clerk: it signs tokens, and publishes its public key on this computer. The backend checks these
 * tokens in exactly the same way as real ones. It also answers {@code GET /v1/users/{id}} like Clerk's Backend API.
 */
public final class FakeClerk implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** The same as WEBSITE_ORIGINS in application-test.yml. */
    public static final String WEBSITE = "https://website.example";

    /** The only key that the fake API accepts. The backend gets it as careerpilot.clerk.secret-key. */
    public static final String SECRET_KEY = "sk_test_only_for_the_fake_clerk";

    /** What the fake API answers for each user id. Users that are not here get 404, as in Clerk. */
    private static final Map<String, Answer> USERS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> REQUESTS = new ConcurrentHashMap<>();
    /** Stands for "the connection breaks before Clerk answers". */
    private static final int BREAK = -1;

    static final RSAKey KEY = newKey();
    private static final String ISSUER = start();

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        // Wins over application-test.yml, but a test can still choose another issuer.
        context.getEnvironment().getPropertySources().addAfter(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new MapPropertySource("fakeClerk", Map.of(
                        "CLERK_ISSUER", ISSUER,
                        "careerpilot.clerk.api-url", ISSUER + "/v1",
                        "careerpilot.clerk.secret-key", SECRET_KEY)));
    }

    /** Clerk knows this user, and the address is their verified primary one. */
    public static void addUser(String clerkUserId, String email) {
        USERS.put(clerkUserId, new Answer(200, user(email, "verified")));
    }

    /** The user has not confirmed the address yet. */
    public static void addUserWithUnverifiedEmail(String clerkUserId, String email) {
        USERS.put(clerkUserId, new Answer(200, user(email, "unverified")));
    }

    /** The API answers with this status for this user, such as 429 when we ask too often. */
    public static void failFor(String clerkUserId, int status) {
        USERS.put(clerkUserId, new Answer(status, "{\"errors\":[{\"code\":\"fake_error\"}]}"));
    }

    public static void breakConnectionFor(String clerkUserId) {
        USERS.put(clerkUserId, new Answer(BREAK, ""));
    }

    /** How often the backend asked the API about this user. */
    public static int requestsFor(String clerkUserId) {
        AtomicInteger count = REQUESTS.get(clerkUserId);
        return count == null ? 0 : count.get();
    }

    /** Like Clerk's answer, with a second verified address first, so the backend must look for the primary one. */
    private static String user(String email, String verification) {
        return """
                {"object":"user","primary_email_address_id":"idn_primary","email_addresses":[
                  {"id":"idn_other","email_address":"not-the-primary@example.com","verification":{"status":"verified"}},
                  {"id":"idn_primary","email_address":"%s","verification":{"status":"%s"}}]}"""
                .formatted(email, verification);
    }

    /** A token like the one that the website sends for a signed-in user. */
    public static String token(String clerkUserId, String email) {
        return token(claims -> claims.subject(clerkUserId).claim("email", email));
    }

    static String token(Consumer<JWTClaimsSet.Builder> change) {
        return token(KEY, change);
    }

    static String token(RSAKey key, Consumer<JWTClaimsSet.Builder> change) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("user_default")
                .claim("email", "default@example.com")
                .claim("azp", WEBSITE)
                .claim("sts", "active")
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now.minusSeconds(5)))
                .expirationTime(Date.from(now.plusSeconds(60)));
        change.accept(claims);
        try {
            SignedJWT token = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims.build());
            token.sign(new RSASSASigner(key));
            return token.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").algorithm(JWSAlgorithm.RS256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            String issuer = "http://localhost:" + server.getAddress().getPort();
            answer(server, "/.well-known/jwks.json", new JWKSet(KEY.toPublicJWK()).toString());
            server.createContext("/v1/users/", FakeClerk::answerUser);
            server.start();
            return issuer;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void answer(HttpServer server, String path, String json) {
        server.createContext(path, exchange -> send(exchange, 200, json));
    }

    private static void answerUser(HttpExchange exchange) throws IOException {
        String clerkUserId = exchange.getRequestURI().getPath().substring("/v1/users/".length());
        REQUESTS.computeIfAbsent(clerkUserId, id -> new AtomicInteger()).incrementAndGet();
        if (!("Bearer " + SECRET_KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            send(exchange, 401, "{\"errors\":[{\"code\":\"authentication_invalid\"}]}");
            return;
        }
        Answer answer = USERS.getOrDefault(clerkUserId, new Answer(404, "{\"errors\":[{\"code\":\"resource_not_found\"}]}"));
        if (answer.status() == BREAK) {
            exchange.close();
            return;
        }
        send(exchange, answer.status(), answer.body());
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private record Answer(int status, String body) {
    }
}
