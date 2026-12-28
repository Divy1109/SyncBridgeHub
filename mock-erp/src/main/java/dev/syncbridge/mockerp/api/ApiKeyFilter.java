package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.MockErpProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Every ERP call needs {@code X-ERP-Api-Key} (docs/12 §3.1); compared in constant time. */
@Component
@Order(1)
class ApiKeyFilter extends OncePerRequestFilter {

    static final String HEADER = "X-ERP-Api-Key";
    private final byte[] expected;

    ApiKeyFilter(MockErpProperties props) {
        this.expected = props.apiKey().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/erp/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String key = req.getHeader(HEADER);
        if (key == null || !MessageDigest.isEqual(expected, key.getBytes(StandardCharsets.UTF_8))) {
            res.setStatus(401);
            res.setContentType("application/problem+json");
            res.getWriter().write("{\"type\":\"urn:mockerp:problem:unauthenticated\",\"status\":401,\"code\":\"unauthenticated\"}");
            return;
        }
        chain.doFilter(req, res);
    }
}
