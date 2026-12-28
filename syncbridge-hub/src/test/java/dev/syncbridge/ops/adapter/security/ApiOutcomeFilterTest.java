package dev.syncbridge.ops.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** ALR-13 (docs/16 §6): the ops-api counts every request and every 5xx or exception. */
class ApiOutcomeFilterTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ApiOutcomeFilter filter = new ApiOutcomeFilter(meters);

    @Test
    void successfulAndRefusedRequestsCountAsRequestsOnly() throws ServletException, IOException {
        run(200);
        run(401);
        run(429);

        assertThat(meters.get("syncbridge.api.requests").counter().count()).isEqualTo(3.0);
        assertThat(meters.get("syncbridge.api.server.errors").counter().count()).isZero();
    }

    @Test
    void fiveHundredAndAnEscapingExceptionCountAsServerErrors() throws ServletException, IOException {
        run(503);
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/status"),
                new MockHttpServletResponse(), (req, res) -> {
                    throw new IllegalStateException("boom");
                })).isInstanceOf(IllegalStateException.class);

        assertThat(meters.get("syncbridge.api.requests").counter().count()).isEqualTo(2.0);
        assertThat(meters.get("syncbridge.api.server.errors").counter().count()).isEqualTo(2.0);
    }

    private void run(int status) throws ServletException, IOException {
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/status"), new MockHttpServletResponse(),
                (req, res) -> ((MockHttpServletResponse) res).setStatus(status));
    }
}
