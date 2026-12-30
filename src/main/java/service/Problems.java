package service;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.net.SocketTimeoutException;
import java.util.Map;
import org.apache.catalina.connector.ClientAbortException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The answer to every error. The client learns nothing about the inside: no message of a library, no type. */
@RestControllerAdvice
class Problems {

    private static final Logger LOG = LoggerFactory.getLogger(Problems.class);

    private static final Map<HttpStatus, String> TEXTS = Map.of(
            HttpStatus.BAD_REQUEST, "the body is not the JSON this route expects",
            HttpStatus.NOT_FOUND, "not found",
            HttpStatus.REQUEST_TIMEOUT, "the body took too long",
            HttpStatus.CONTENT_TOO_LARGE, "the body is too large",
            HttpStatus.INTERNAL_SERVER_ERROR, "internal error",
            // Of a request that takes too long; a canary has to see it.
            HttpStatus.SERVICE_UNAVAILABLE, "timeout");

    record Problem(String error) {}

    @ExceptionHandler
    ResponseEntity<Problem> answer(Exception exception, HttpServletRequest request) {
        var expired = request.getAttribute(Deadline.ATTRIBUTE) instanceof Deadline deadline && deadline.hasExpired();
        var status = expired ? HttpStatus.SERVICE_UNAVAILABLE : statusOf(exception);
        if (status == HttpStatus.INTERNAL_SERVER_ERROR) {
            LOG.error("request failed", exception);
        }
        return problem(status);
    }

    /** For what the server itself refuses while a route runs, such as a body that is too slow. */
    @RestController
    static class OfTheServer implements ErrorController {

        @RequestMapping("/error")
        ResponseEntity<Problem> answer(@RequestAttribute(RequestDispatcher.ERROR_STATUS_CODE) int status) {
            return problem(HttpStatus.valueOf(status));
        }
    }

    private static ResponseEntity<Problem> problem(HttpStatus status) {
        return ResponseEntity.status(status).body(new Problem(TEXTS.getOrDefault(status, status.getReasonPhrase())));
    }

    private static HttpStatus statusOf(Exception exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof LimitedBody.TooLargeException) {
                return HttpStatus.CONTENT_TOO_LARGE;
            }
            if (cause instanceof SocketTimeoutException) {
                return HttpStatus.REQUEST_TIMEOUT;
            }
            if (cause instanceof ClientAbortException) {
                return HttpStatus.BAD_REQUEST; // nobody gets it, and it is no error of the app
            }
        }
        if (exception instanceof HttpMessageNotReadableException) {
            return HttpStatus.BAD_REQUEST;
        }
        // Spring's own: an unknown path, a method or media type that the route does not take.
        return exception instanceof ErrorResponse response
                ? HttpStatus.valueOf(response.getStatusCode().value())
                : HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
