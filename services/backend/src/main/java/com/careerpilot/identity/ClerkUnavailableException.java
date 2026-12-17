package com.careerpilot.identity;

/** Clerk's API did not answer, or asked us to wait. The same request may work a moment later. */
public class ClerkUnavailableException extends RuntimeException {

    ClerkUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
