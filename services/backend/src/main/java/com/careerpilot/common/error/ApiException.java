package com.careerpilot.common.error;

/** Thrown by a service when a rule stops the request. The client sees the code and the message. */
public class ApiException extends RuntimeException {

    private final ErrorCode code;

    public ApiException(ErrorCode code) {
        this(code, code.message());
    }

    /** The message is shown to the user, so never put a secret or an internal detail in it. */
    public ApiException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
