package com.careerpilot.common.error;

import com.careerpilot.common.trace.TraceId;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatusCode;

/** The body of every error response (v1.0 blueprint, section 8.10). */
public record ApiError(
        Instant timestamp, int status, String code, String message, String traceId, List<FieldError> fieldErrors) {

    public record FieldError(String field, String message) {
    }

    public static ApiError of(ErrorCode code) {
        return of(code, code.status(), code.message(), List.of());
    }

    static ApiError of(ErrorCode code, HttpStatusCode status, String message, List<FieldError> fieldErrors) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        return new ApiError(now, status.value(), code.name(), message, TraceId.current(), fieldErrors);
    }
}
