package com.careerpilot.common.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/**
 * The codes a client can receive. Add the codes of each feature here. The planned ones are in
 * Appendix A of the amendment.
 */
public enum ErrorCode {

    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "The request is not valid. Check it and try again."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Sign in to continue."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "You do not have access to this."),
    ACCOUNT_NOT_ACTIVE(HttpStatus.FORBIDDEN, "This account is not active."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "We could not find this."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "This address does not support that method."),
    PROFILE_NOT_FOUND(HttpStatus.NOT_FOUND, "You have not created your profile yet."),
    PROFILE_EXISTS(HttpStatus.CONFLICT, "You already have a profile. Change it instead of creating another one."),
    PROFILE_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "We could not find this in your profile."),
    SECTION_FULL(HttpStatus.CONFLICT, "This part of your profile is full. Remove something before you add more."),
    SKILL_EXISTS(HttpStatus.CONFLICT, "You already have this skill. Change it instead of adding it again."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong on our side. Try again later."),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "This service is not available right now. Try again in a minute.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public String message() {
        return message;
    }

    /** The general code for a status that Spring or Tomcat chose. */
    static ErrorCode forStatus(HttpStatusCode status) {
        return switch (status.value()) {
            case 401 -> UNAUTHENTICATED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            default -> status.is4xxClientError() ? INVALID_REQUEST : INTERNAL_ERROR;
        };
    }
}
