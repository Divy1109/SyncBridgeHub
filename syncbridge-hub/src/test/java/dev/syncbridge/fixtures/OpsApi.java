package dev.syncbridge.fixtures;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** An HTTP client for the ops-api of a test context, with tokens from {@link OpsTokens}. */
public final class OpsApi {

    public static final String OPERATOR_ID = "005J0000000NwTrIAK";
    public static final String OPERATOR_NAME = "operator@syncbridge.example";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Supplier<Integer> port;
    private final MutableClock clock;
    private final HttpClient http = HttpClient.newHttpClient();

    public OpsApi(Supplier<Integer> port, MutableClock clock) {
        this.port = port;
        this.clock = clock;
    }

    public String token(String sub) {
        return OpsTokens.token(sub, clock.instant());
    }

    public HttpResponse<String> get(String path, String token) {
        return send(HttpRequest.newBuilder(uri(path)).GET(), token, Map.of());
    }

    public HttpResponse<String> get(String path, String token, Map<String, String> headers) {
        return send(HttpRequest.newBuilder(uri(path)).GET(), token, headers);
    }

    /** GET as {@code sub}, expecting 200; the parsed body. */
    public JsonNode read(String path, String sub) {
        HttpResponse<String> r = get(path, token(sub));
        if (r.statusCode() != 200) {
            throw new AssertionError("GET " + path + " as " + sub + " → " + r.statusCode() + " " + r.body());
        }
        return JSON.readTree(r.body());
    }

    public HttpResponse<String> send(String method, String path, String token, String body,
                                     Map<String, String> headers) {
        return send(HttpRequest.newBuilder(uri(path)).method(method, HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json"), token, headers);
    }

    public static Map<String, String> actor(String key) {
        return Map.of("Idempotency-Key", key, "X-SB-Actor-Id", OPERATOR_ID, "X-SB-Actor-Name", OPERATOR_NAME);
    }

    public static JsonNode json(String body) {
        return JSON.readTree(body);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port.get() + path);
    }

    private HttpResponse<String> send(HttpRequest.Builder b, String token, Map<String, String> headers) {
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        headers.forEach(b::header);
        try {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
