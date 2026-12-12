package com.careerpilot.common.error;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Answers errors that happen outside a controller, such as in a filter. */
@RestController
class ErrorPageController implements ErrorController {

    private static final Logger log = LoggerFactory.getLogger(ErrorPageController.class);

    @RequestMapping("${spring.web.error.path:/error}")
    ResponseEntity<ApiError> error(HttpServletRequest request) {
        // There is no status when a signed-in user opens this address directly.
        HttpStatusCode status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer value
                ? HttpStatusCode.valueOf(value)
                : ErrorCode.NOT_FOUND.status();
        if (request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) instanceof Throwable cause) {
            // Tomcat has just logged the stack trace, but without the trace id.
            log.error("Request failed outside a controller: {}", cause.toString());
        }
        ErrorCode code = ErrorCode.forStatus(status);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.of(code, status, code.message(), List.of()));
    }
}
