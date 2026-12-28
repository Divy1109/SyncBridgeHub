package dev.syncbridge.mockerp.chaos;

import dev.syncbridge.mockerp.MockErpProperties;
import dev.syncbridge.mockerp.domain.FaultRule;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Applies ERP-10 HTTP faults to {@code /erp/v1/**} (docs/12 §3.2): 5xx/429 without doing the work; {@code TIMEOUT}
 * holds past the hub's read timeout without doing the work; {@code DELAY} waits then does the work;
 * {@code COMMIT_THEN_DROP} does and commits the work (with its idempotency record), then holds the reply past the
 * hub's read timeout and discards it, so the caller sees a timeout for work that succeeded (FC-33).
 */
@Component
@Order(2)
class ChaosFilter extends OncePerRequestFilter {

    static final String FAULT_HEADER = "X-Mock-Erp-Fault";
    private static final Logger log = LoggerFactory.getLogger(ChaosFilter.class);
    private final FaultRuleService faults;
    private final long holdMs;

    ChaosFilter(FaultRuleService faults, MockErpProperties props) {
        this.faults = faults;
        this.holdMs = props.chaos().holdMs();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(FaultRuleService.API_PREFIX + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Optional<FaultRule> picked = faults.pick(req.getMethod(), req.getRequestURI());
        if (picked.isEmpty()) {
            chain.doFilter(req, res);
            return;
        }
        FaultRule rule = picked.get();
        log.info("fault {} on {} {} (rule {})", rule.faultType(), req.getMethod(), req.getRequestURI(), rule.id());
        res.setHeader(FAULT_HEADER, rule.faultType().name());
        switch (rule.faultType()) {
            case HTTP_500 -> problem(res, 500, "internal-error");
            case HTTP_503 -> problem(res, 503, "unavailable");
            case HTTP_429 -> {
                res.setHeader("Retry-After", "1");
                problem(res, 429, "rate-limited");
            }
            case TIMEOUT -> {
                hold(holdMs);
                problem(res, 504, "timeout");
            }
            case DELAY -> {
                hold(rule.delayMs());
                chain.doFilter(req, res);
            }
            case COMMIT_THEN_DROP -> {
                ContentCachingResponseWrapper discarded = new ContentCachingResponseWrapper(res);
                chain.doFilter(req, discarded);
                hold(holdMs);
                // the body is never copied to the real response: the caller has already given up
                res.setStatus(504);
                res.setHeader("Connection", "close");
            }
            default -> chain.doFilter(req, res);
        }
    }

    private static void problem(HttpServletResponse res, int status, String code) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.getWriter().write("{\"type\":\"urn:mockerp:problem:" + code + "\",\"status\":" + status
                + ",\"code\":\"" + code + "\",\"detail\":\"injected fault\"}");
    }

    private static void hold(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
