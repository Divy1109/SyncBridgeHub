package dev.syncbridge.platform.adapter.web;

import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.api.IdGenerator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Reads or creates {@code X-Correlation-Id}, puts it in the MDC and echoes it on every response (docs/11 §2.2). */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter extends OncePerRequestFilter {

    private final IdGenerator ids;

    CorrelationIdFilter(IdGenerator ids) {
        this.ids = ids;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = parse(request.getHeader(CorrelationContext.HEADER));
        response.setHeader(CorrelationContext.HEADER, id.toString());
        response.setHeader("Cache-Control", "no-store");
        try (CorrelationContext.Scope ignored = CorrelationContext.open(id)) {
            chain.doFilter(request, response);
        }
    }

    private UUID parse(String header) {
        if (header != null) {
            try {
                return UUID.fromString(header.trim());
            } catch (IllegalArgumentException ignored) {
                // An invalid client value is replaced, never trusted.
            }
        }
        return ids.newId();
    }
}
