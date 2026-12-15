package com.careerpilot.security;

import com.careerpilot.identity.CurrentUser;
import com.careerpilot.identity.IdentityService;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Turns a verified token into our own user. It runs for every request with a token, so no endpoint can forget
 * to check that the account is active.
 */
@Component
class SignedInUserConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final IdentityService identities;

    SignedInUserConverter(IdentityService identities) {
        this.identities = identities;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt token) {
        CurrentUser user = identities.findActive(token.getSubject(), token.getClaimAsString("email"))
                .orElseThrow(() -> new DisabledException("The user or the workspace is not active"));
        return new JwtAuthenticationToken(token, user, List.of());
    }
}
