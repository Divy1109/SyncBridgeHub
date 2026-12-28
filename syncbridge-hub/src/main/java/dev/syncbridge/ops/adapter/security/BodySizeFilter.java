package dev.syncbridge.ops.adapter.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** docs/11 §2.1: request bodies above 64 KB are refused with {@code 413 payload-too-large} before anything reads them. */
final class BodySizeFilter extends OncePerRequestFilter {

    private final long maxBytes;
    private final ProblemResponses problems;

    BodySizeFilter(long maxBytes, ProblemResponses problems) {
        this.maxBytes = maxBytes;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (req.getContentLengthLong() > maxBytes) {
            problems.write(req, res, 413, "payload-too-large", "Request body is larger than " + maxBytes + " bytes",
                    null);
            return;
        }
        chain.doFilter(req, res);
    }
}
