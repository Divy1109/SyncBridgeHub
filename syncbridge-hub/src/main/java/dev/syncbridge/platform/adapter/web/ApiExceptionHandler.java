package dev.syncbridge.platform.adapter.web;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** The one mapping from failures to RFC 9457 problems with stable codes (docs/11 §2.9). */
@RestControllerAdvice
class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    static final String TYPE_PREFIX = "urn:syncbridge:problem:";

    @ExceptionHandler(ApiProblemException.class)
    ResponseEntity<ProblemDetail> problem(ApiProblemException e, HttpServletRequest req) {
        ResponseEntity<ProblemDetail> r = build(e.status(), e.code(), e.getMessage(), req);
        e.properties().forEach(r.getBody()::setProperty);
        if (e.status() == 429 || e.status() == 503) {
            return ResponseEntity.status(e.status()).headers(retryAfter("60")).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(r.getBody());
        }
        return r;
    }

    @ExceptionHandler(OptimisticConflictException.class)
    ResponseEntity<ProblemDetail> optimistic(OptimisticConflictException e, HttpServletRequest req) {
        return build(409, "conflict-changed", e.getMessage(), req);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> invalid(MethodArgumentNotValidException e, HttpServletRequest req) {
        ResponseEntity<ProblemDetail> r = build(400, "validation-failed", "Request has invalid fields", req);
        List<Map<String, String>> errors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> Map.of("field", f.getField(), "message", String.valueOf(f.getDefaultMessage()))).toList();
        r.getBody().setProperty("errors", errors);
        return r;
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class})
    ResponseEntity<ProblemDetail> badInput(Exception e, HttpServletRequest req) {
        return build(400, "validation-failed", "Request has invalid parameters", req);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> missingHeader(MissingRequestHeaderException e, HttpServletRequest req) {
        String header = e.getHeaderName();
        if ("Idempotency-Key".equalsIgnoreCase(header)) {
            return build(400, "idempotency-key-missing", "Idempotency-Key header is required", req);
        }
        if (header.toLowerCase().startsWith("x-sb-actor")) {
            return build(400, "actor-missing", "Actor headers are required for mutations", req);
        }
        return build(400, "validation-failed", "Missing header " + header, req);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> malformed(HttpMessageNotReadableException e, HttpServletRequest req) {
        return build(400, "malformed-json", "Body is not valid JSON for this request", req);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemDetail> noResource(NoResourceFoundException e, HttpServletRequest req) {
        return build(404, "not-found", "No such resource", req);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> method(HttpRequestMethodNotSupportedException e, HttpServletRequest req) {
        return build(405, "method-not-allowed", "Method not allowed", req);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> media(HttpMediaTypeNotSupportedException e, HttpServletRequest req) {
        return build(415, "unsupported-media-type", "Use application/json", req);
    }

    /** Classified domain failures raised by module services (docs/13 §3) as the docs/11 §2.9 codes. */
    @ExceptionHandler(dev.syncbridge.platform.domain.SyncBridgeException.class)
    ResponseEntity<ProblemDetail> classified(dev.syncbridge.platform.domain.SyncBridgeException e,
                                             HttpServletRequest req) {
        return switch (e.code()) {
            case NOT_FOUND -> build(404, "not-found", String.valueOf(e.getMessage()), req);
            case INVALID_STATE -> build(409, "invalid-state", String.valueOf(e.getMessage()), req);
            case VALIDATION_FAILED -> build(400, "validation-failed", String.valueOf(e.getMessage()), req);
            case OPTIMISTIC_CONFLICT -> build(409, "conflict-changed", String.valueOf(e.getMessage()), req);
            default -> internal(e, req);
        };
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> forbidden(AccessDeniedException e, HttpServletRequest req) {
        return build(403, "forbidden", "Role not allowed", req);
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    ResponseEntity<ProblemDetail> unavailable(Exception e, HttpServletRequest req) {
        log.warn("Database unavailable for {}: {}", req.getRequestURI(), e.getMessage());
        ResponseEntity<ProblemDetail> r = build(503, "dependency-unavailable", "Database unavailable", req);
        return ResponseEntity.status(503).headers(retryAfter("10")).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(r.getBody());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> internal(Exception e, HttpServletRequest req) {
        log.error("Unhandled error on {} {}", req.getMethod(), req.getRequestURI(), e);
        return build(500, "internal-error", "Unexpected error; see logs with the correlation ID", req);
    }

    static ResponseEntity<ProblemDetail> build(int status, String code, String detail, HttpServletRequest req) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(status), detail);
        p.setType(URI.create(TYPE_PREFIX + code));
        p.setTitle(HttpStatus.valueOf(status).getReasonPhrase());
        p.setInstance(URI.create(req.getRequestURI()));
        p.setProperty("code", code);
        CorrelationContext.current().ifPresent(id -> p.setProperty("correlationId", id.toString()));
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(p);
    }

    private static HttpHeaders retryAfter(String seconds) {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.RETRY_AFTER, seconds);
        return h;
    }
}
