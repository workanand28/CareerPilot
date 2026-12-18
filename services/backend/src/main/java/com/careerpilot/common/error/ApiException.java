package com.careerpilot.common.error;

import com.careerpilot.common.error.ApiError.FieldError;
import java.util.List;

/** Thrown by a service when a rule stops the request. The client sees the code and the message. */
public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final List<FieldError> fieldErrors;

    public ApiException(ErrorCode code) {
        this(code, code.message());
    }

    /** The message is shown to the user, so never put a secret or an internal detail in it. */
    public ApiException(ErrorCode code, String message) {
        this(code, message, List.of());
    }

    private ApiException(ErrorCode code, String message, List<FieldError> fieldErrors) {
        super(message);
        this.code = code;
        this.fieldErrors = fieldErrors;
    }

    /**
     * A field breaks a rule that the annotations on the request cannot check, such as a rule that needs two
     * fields. The client gets {@code INVALID_REQUEST}, with the field in {@code fieldErrors}, as for an annotation.
     */
    public static ApiException invalidField(String field, String message) {
        return new ApiException(ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST.message(),
                List.of(new FieldError(field, message)));
    }

    public ErrorCode code() {
        return code;
    }

    public List<FieldError> fieldErrors() {
        return fieldErrors;
    }
}
