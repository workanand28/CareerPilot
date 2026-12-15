package com.careerpilot.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/** The checks that only Clerk tokens need. Spring checks the signature, the issuer and the expiry by itself. */
@Component
class ClerkTokenValidator implements OAuth2TokenValidator<Jwt> {

    private final WebsiteSettings website;

    ClerkTokenValidator(WebsiteSettings website) {
        this.website = website;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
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
