package com.careerpilot.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks Clerk's Backend API for the email of a user. The backend does this only for a user it does not know yet,
 * when the token has no email.
 */
@Component
@EnableConfigurationProperties(ClerkSettings.class)
class ClerkUsers {

    private static final Pattern SECRET_KEY = Pattern.compile("sk_(test|live)_\\S+");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final ClerkSettings settings;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /** The dashboard sends several requests at once for a new user. They wait for one answer from Clerk. */
    private final Cache<String, String> emails =
            Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(1)).maximumSize(10_000).build();

    ClerkUsers(ClerkSettings settings, JsonMapper json) {
        // The messages name the setting, never its value: a wrong key may be a real key with a typing mistake.
        if (settings.secretKey() == null || !SECRET_KEY.matcher(settings.secretKey()).matches()) {
            throw new IllegalStateException("CLERK_SECRET_KEY must be the secret key from the Clerk dashboard, "
                    + "\"API keys\": sk_test_... or sk_live_...");
        }
        Objects.requireNonNull(settings.apiUrl(), "careerpilot.clerk.api-url is missing");
        this.settings = settings;
        this.json = json;
    }

    /**
     * The user's primary email, if Clerk says it is verified.
     *
     * @throws ClerkUnavailableException when Clerk does not answer or asks us to wait
     * @throws IllegalStateException     when Clerk refuses our key, does not know the user or has no verified email
     */
    String primaryEmail(String clerkUserId) {
        return emails.get(clerkUserId, this::fetch);
    }

    private String fetch(String clerkUserId) {
        URI address = UriComponentsBuilder.fromUri(settings.apiUrl()).pathSegment("users", clerkUserId)
                .encode().build().toUri();
        HttpRequest request = HttpRequest.newBuilder(address).timeout(TIMEOUT).GET()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.secretKey())
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ClerkUnavailableException("Clerk's API does not answer", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ClerkUnavailableException("Stopped while waiting for Clerk's API", e);
        }

        int status = response.statusCode();
        if (status == 429 || status >= 500) {
            throw new ClerkUnavailableException("Clerk's API answered " + status, null);
        }
        if (status == 401 || status == 403) {
            throw new IllegalStateException("Clerk refused CLERK_SECRET_KEY. It must be the secret key of the same "
                    + "Clerk application and instance as CLERK_ISSUER.");
        }
        if (status != 200) {
            throw new IllegalStateException("Clerk's API answered " + status + " for the user " + clerkUserId);
        }
        User user = json.readValue(response.body(), User.class);
        return user.verifiedPrimaryEmail().orElseThrow(() -> new IllegalStateException(
                "Clerk has no verified primary email for the user " + clerkUserId));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record User(
            @JsonProperty("primary_email_address_id") String primaryEmailAddressId,
            @JsonProperty("email_addresses") List<EmailAddress> emailAddresses) {

        Optional<String> verifiedPrimaryEmail() {
            if (primaryEmailAddressId == null || emailAddresses == null) {
                return Optional.empty();
            }
            return emailAddresses.stream()
                    .filter(address -> primaryEmailAddressId.equals(address.id()) && address.isVerified())
                    .map(EmailAddress::emailAddress)
                    .filter(email -> email != null && email.contains("@"))
                    .findFirst();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmailAddress(
            String id, @JsonProperty("email_address") String emailAddress, Verification verification) {

        boolean isVerified() {
            return verification != null && "verified".equals(verification.status());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Verification(String status) {
    }
}
