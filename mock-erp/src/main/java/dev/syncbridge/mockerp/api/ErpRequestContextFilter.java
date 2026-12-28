package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.service.RequestContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Carries {@code X-Correlation-Id} and the {@code Idempotency-Key} (hub command ID) into emitted events. */
@Component
@Order(0)
class ErpRequestContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RequestContext.set(new RequestContext.Values(uuidOr(request.getHeader("X-Correlation-Id"), UUID.randomUUID()),
                uuidOr(request.getHeader("Idempotency-Key"), null)));
        try {
            chain.doFilter(request, response);
        } finally {
            RequestContext.clear();
        }
    }

    private static @Nullable UUID uuidOr(@Nullable String value, @Nullable UUID fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
