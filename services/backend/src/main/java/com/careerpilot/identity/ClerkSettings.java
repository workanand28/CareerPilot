package com.careerpilot.identity;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Clerk's Backend API, which the backend asks for the email of a new user. {@link ClerkUsers} checks the values.
 * Not with {@code @Validated}, because Spring prints a value that fails validation, and this one is secret.
 *
 * @param secretKey from the Clerk dashboard, "API keys". It must belong to the same Clerk application as
 *                  CLERK_ISSUER. Never log it
 * @param apiUrl    "https://api.clerk.com/v1", or the fake Clerk in the tests
 */
@ConfigurationProperties("careerpilot.clerk")
record ClerkSettings(String secretKey, URI apiUrl) {

    @Override
    public String toString() {
        return "ClerkSettings[secretKey=(hidden), apiUrl=" + apiUrl + "]";
    }
}
