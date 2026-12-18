package com.careerpilot.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * The checks that Spring does not do. Spring checks the signature, the issuer, and the expiry if there is one.
 */
@Component
class ClerkTokenValidator implements OAuth2TokenValidator<Jwt> {

    private final WebsiteSettings website;

    ClerkTokenValidator(WebsiteSettings website) {
        this.website = website;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        // Spring accepts a token without an expiry, which would never expire. Clerk always sets one.
        if (token.getExpiresAt() == null) {
            return refuse("The token has no expiry");
        }
        // The Clerk user id. Without it the backend would find nobody, or create an account for a blank name.
        if (token.getSubject() == null || token.getSubject().isBlank()) {
            return refuse("The token names no user");
        }
        // The website that the token was made for. Clerk leaves it out when the browser did not say where the
        // request came from, and its guide says to accept such a token.
        String authorizedParty = token.getClaimAsString("azp");
        if (authorizedParty != null && !website.origins().contains(authorizedParty)) {
            return refuse("The token was made for another website: " + authorizedParty);
        }
        // Clerk still waits for a step, such as a new password. The website shows these users as signed out too.
        if ("pending".equals(token.getClaimAsString("sts"))) {
            return refuse("The sign-in is not complete");
        }
        return OAuth2TokenValidatorResult.success();
    }

    private static OAuth2TokenValidatorResult refuse(String reason) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", reason, null));
    }
}
