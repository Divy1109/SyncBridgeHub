package dev.syncbridge.ops.adapter.security;

import dev.syncbridge.platform.api.CorrelationContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Problem responses written by filters, before a controller runs (docs/11 §2.9): {@code 401 unauthenticated} with no
 * reason in the body (the reason is logged at INFO with the correlation ID, docs/14 §3), {@code 403 forbidden},
 * {@code 413}, {@code 429}. Counts {@code syncbridge.api.auth.failures} (docs/14 §10).
 */
public final class ProblemResponses implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ProblemResponses.class);

    private final JsonMapper json;
    private final Counter authFailures;

    public ProblemResponses(JsonMapper json, MeterRegistry meters) {
        this.json = json;
        this.authFailures = meters.counter("syncbridge.api.auth.failures");
    }

    @Override
    public void commence(HttpServletRequest req, HttpServletResponse res, AuthenticationException e) throws IOException {
        authFailures.increment();
        LOG.info("ops-api 401 on {} {}: {}", req.getMethod(), req.getRequestURI(), e.getMessage());
        res.setHeader("WWW-Authenticate", "Bearer");
        write(req, res, 401, "unauthenticated", "Authentication required", null);
    }

    @Override
    public void handle(HttpServletRequest req, HttpServletResponse res, AccessDeniedException e) throws IOException {
        authFailures.increment();
        LOG.info("ops-api 403 on {} {}", req.getMethod(), req.getRequestURI());
        write(req, res, 403, "forbidden", "Role not allowed", null);
    }

    /** Writes an RFC 9457 problem with the SyncBridge URN type, stable code and correlation ID. */
    public void write(HttpServletRequest req, HttpServletResponse res, int status, String code, String detail,
                      String retryAfterSeconds) throws IOException {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", "urn:syncbridge:problem:" + code);
        p.put("title", HttpStatus.valueOf(status).getReasonPhrase());
        p.put("status", status);
        p.put("detail", detail);
        p.put("instance", req.getRequestURI());
        p.put("code", code);
        CorrelationContext.current().ifPresent(id -> p.put("correlationId", id.toString()));
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.setCharacterEncoding("UTF-8");
        if (retryAfterSeconds != null) {
            res.setHeader("Retry-After", retryAfterSeconds);
        }
        res.getWriter().write(json.writeValueAsString(p));
    }
}
