package dev.syncbridge.fixtures;

import dev.syncbridge.ops.adapter.security.RateLimits;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The ops-api over HTTP with tokens of {@link OpsTokens} (current and next keys trusted, org {@code 00DJ…}). */
public abstract class AbstractOpsApiIT extends AbstractHubIT {

    public static final String OPERATOR_ID = OpsApi.OPERATOR_ID;
    public static final String OPERATOR_NAME = OpsApi.OPERATOR_NAME;

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    private RateLimits rateLimits;

    protected OpsApi api;

    @BeforeEach
    void opsApi() {
        rateLimits.reset(); // the clock restarts at the same instant in every test, so buckets would never refill
        api = new OpsApi(() -> port, clock);
    }

    protected String token(String sub) {
        return api.token(sub);
    }

    protected HttpResponse<String> get(String path, String token) {
        return api.get(path, token);
    }

    protected HttpResponse<String> send(String method, String path, String token, String body,
                                        Map<String, String> headers) {
        return api.send(method, path, token, body, headers);
    }

    protected static Map<String, String> actor(String key) {
        return OpsApi.actor(key);
    }
}
