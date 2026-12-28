package dev.syncbridge.ops.adapter.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * docs/11 §2.7: per principal ({@code sub} + {@code X-SB-Actor-Id}) 60 reads and 20 mutations per minute, as
 * in-process token buckets refilled continuously; a dry run counts as a read. Exceeded → {@code 429 rate-limited}
 * with {@code Retry-After}. Runs after authentication; anonymous requests are left to the 401.
 */
final class RateLimitFilter extends OncePerRequestFilter {

    private final int readsPerMinute;
    private final int mutationsPerMinute;
    private final RateLimits limits;
    private final ProblemResponses problems;

    RateLimitFilter(int readsPerMinute, int mutationsPerMinute, RateLimits limits, ProblemResponses problems) {
        this.readsPerMinute = readsPerMinute;
        this.mutationsPerMinute = mutationsPerMinute;
        this.limits = limits;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) {
            chain.doFilter(req, res);
            return;
        }
        if ("syncbridge-console".equals(jwt.getClaimAsString("iss"))
                && (!jwt.getClaimAsString("actor").equals(req.getHeader("X-SB-Actor-Id"))
                    || !jwt.getClaimAsString("name").equals(req.getHeader("X-SB-Actor-Name")))) {
            problems.write(req, res, 401, "unauthenticated", "Invalid actor", null);
            return;
        }
        boolean mutation = !req.getMethod().equals("GET") && !"true".equals(req.getParameter("dryRun"));
        int limit = mutation ? mutationsPerMinute : readsPerMinute;
        String key = jwt.getSubject() + "|" + req.getHeader("X-SB-Actor-Id") + "|" + (mutation ? "m" : "r");
        long waitMillis = limits.take(key, limit);
        if (waitMillis > 0) {
            problems.write(req, res, 429, "rate-limited", "Too many requests; at most " + limit + " per minute",
                    String.valueOf(Math.max(1, (waitMillis + 999) / 1000)));
            return;
        }
        chain.doFilter(req, res);
    }
}
