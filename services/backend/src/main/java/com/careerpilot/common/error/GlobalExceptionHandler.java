package com.careerpilot.common.error;

import com.careerpilot.common.error.ApiError.FieldError;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every exception from a controller into an {@link ApiError}. */
@RestControllerAdvice
class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler
    ResponseEntity<Object> handleApiException(ApiException ex, WebRequest request) {
        HttpStatusCode status = ex.code().status();
        ApiError body = ApiError.of(ex.code(), status, ex.getMessage(), ex.fieldErrors());
        return handleExceptionInternal(ex, body, new HttpHeaders(), status, request);
    }

    /** Spring Security answers these, in SecurityErrorHandler. */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    void leaveToSpringSecurity(RuntimeException ex) {
        throw ex;
    }

    @ExceptionHandler
    ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        return handleExceptionInternal(ex, null, new HttpHeaders(), ErrorCode.INTERNAL_ERROR.status(), request);
    }

    /** Spring sends its own exceptions here too, such as a missing page or a failed validation. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.is5xxServerError()) {
            log.error("Request failed: {}", request.getDescription(false), ex);
        }
        if (!(body instanceof ApiError)) {
            // Spring's own text can name classes and values, so it stays out of the response.
            ErrorCode code = ErrorCode.forStatus(status);
            body = ApiError.of(code, status, code.message(), fieldErrors(ex));
        }
        HttpHeaders jsonHeaders = HttpHeaders.copyOf(headers);
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        return super.handleExceptionInternal(ex, body, jsonHeaders, status, request);
    }

    private static List<FieldError> fieldErrors(Exception ex) {
        return switch (ex) {
            case BindException bind -> fieldErrors(bind.getFieldErrors()).toList();
            case HandlerMethodValidationException method ->
                method.getParameterValidationResults().stream().flatMap(GlobalExceptionHandler::fieldErrors).toList();
            default -> List.of();
        };
    }

    private static Stream<FieldError> fieldErrors(ParameterValidationResult result) {
        if (result instanceof ParameterErrors body) {
            return fieldErrors(body.getFieldErrors());
        }
        String parameter = result.getMethodParameter().getParameterName();
        return result.getResolvableErrors().stream().map(e -> new FieldError(parameter, e.getDefaultMessage()));
    }

    private static Stream<FieldError> fieldErrors(List<org.springframework.validation.FieldError> errors) {
        // For a value of the wrong type, Spring's text names Java classes.
        return errors.stream().map(e -> new FieldError(
                e.getField(), e.isBindingFailure() ? "has the wrong type" : e.getDefaultMessage()));
    }
}
