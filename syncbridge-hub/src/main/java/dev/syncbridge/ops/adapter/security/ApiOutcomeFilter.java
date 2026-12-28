package dev.syncbridge.ops.adapter.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * ALR-13 (docs/16 §6): counts every ops-api request ({@code syncbridge.api.requests}) and every one that ends in a
 * 5xx or an exception ({@code syncbridge.api.server.errors}). First in the ops chain, so refused requests count too.
 */
final class ApiOutcomeFilter extends OncePerRequestFilter {

    private final Counter requests;
    private final Counter serverErrors;

    ApiOutcomeFilter(MeterRegistry meters) {
        this.requests = meters.counter("syncbridge.api.requests");
        this.serverErrors = meters.counter("syncbridge.api.server.errors");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        requests.increment();
        boolean failed = true;
        try {
            chain.doFilter(req, res);
            failed = res.getStatus() >= 500;
        } finally {
            if (failed) {
                serverErrors.increment();
            }
        }
    }
}
