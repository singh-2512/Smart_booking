package com.smartbooking.web;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.ratelimit.RateLimitedException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Translates exceptions from controllers into Problem Details (API-03, API-05). Every
 * response uses a {@link ProblemType}; unexpected exceptions become a generic 500 and
 * never reveal stack traces, SQL or exception messages to the client.
 */
@ApiProcess
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApi(ApiException ex, HttpServletRequest request) {
        ProblemDetail problem = Problems.of(ex.problemType(), ex.getMessage(), request.getRequestURI(), ex.properties());
        if (ex instanceof RateLimitedException limited) {
            return ResponseEntity.status(problem.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(limited.retryAfterSeconds())).body(problem);
        }
        return respond(problem);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(ApiExceptionHandler::fieldError)
                .toList();
        return respond(Problems.of(ProblemType.VALIDATION_ERROR, "One or more fields are invalid.",
                request.getRequestURI(), Map.of("errors", errors)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof PayloadTooLargeException) {
                return respond(Problems.of(ProblemType.PAYLOAD_TOO_LARGE, "The request body is too large.",
                        request.getRequestURI()));
            }
        }
        // The parser message can echo input; it is logged at debug level only.
        log.debug("Unreadable request body", ex);
        return respond(Problems.of(ProblemType.MALFORMED_REQUEST, "The request body is missing or is not valid JSON.",
                request.getRequestURI()));
    }

    /** A query or path parameter of the wrong type (e.g. an invalid UUID or enum value). */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.VALIDATION_ERROR, "One or more parameters are invalid.",
                request.getRequestURI(), Map.of("errors", List.of(Map.of("field", ex.getName(), "message", "is invalid")))));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ProblemDetail> handleMissingParameter(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.VALIDATION_ERROR, "One or more parameters are missing.",
                request.getRequestURI(), Map.of("errors", List.of(Map.of("field", ex.getParameterName(), "message", "is required")))));
    }

    /** Optimistic-lock failure on any versioned entity. */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleOptimisticLock(
            ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.RESOURCE_MODIFIED,
                "This item was changed by someone else at the same time. Reload and try again.", request.getRequestURI()));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMediaType(HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.UNSUPPORTED_MEDIA_TYPE, "Send the request body as application/json.",
                request.getRequestURI()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMethod(HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.METHOD_NOT_ALLOWED,
                "Method " + ex.getMethod() + " is not supported for this resource.", request.getRequestURI()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemDetail> handleNotFound(NoResourceFoundException ex, HttpServletRequest request) {
        return respond(Problems.of(ProblemType.NOT_FOUND, "No resource exists at this path.", request.getRequestURI()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return respond(Problems.of(ProblemType.INTERNAL_ERROR, "An unexpected error occurred.", request.getRequestURI()));
    }

    private static ResponseEntity<ProblemDetail> respond(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus()).body(problem);
    }

    private static Map<String, String> fieldError(FieldError error) {
        String message = error.getDefaultMessage() == null ? "is invalid" : error.getDefaultMessage();
        return Map.of("field", error.getField(), "message", message);
    }
}
