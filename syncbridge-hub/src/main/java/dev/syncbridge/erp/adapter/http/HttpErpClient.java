package dev.syncbridge.erp.adapter.http;

import dev.syncbridge.erp.port.ErpClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * {@link ErpClient} over the JDK HTTP client (docs/12 §3.1): connect 2 s, read 5 s, {@code X-ERP-Api-Key},
 * {@code Idempotency-Key}, {@code X-Correlation-Id}. No resilience decorators yet (T-4.1 adds them around this).
 */
public class HttpErpClient implements ErpClient {

    private final HttpClient http;
    private final String baseUrl;
    private final String apiKey;
    private final Duration readTimeout;

    public HttpErpClient(String baseUrl, String apiKey, Duration connectTimeout, Duration readTimeout) {
        this.http = HttpClient.newBuilder().connectTimeout(connectTimeout).version(HttpClient.Version.HTTP_1_1)
                .executor(Executors.newVirtualThreadPerTaskExecutor()).build();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.readTimeout = readTimeout;
    }

    @Override
    public ErpResponse send(ErpCall call, UUID idempotencyKey, @Nullable UUID correlationId) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + call.path())).timeout(readTimeout)
                .header("X-ERP-Api-Key", apiKey)
                .header("Idempotency-Key", idempotencyKey.toString())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, application/problem+json")
                .method(call.method(), call.jsonBody() == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(call.jsonBody()));
        if (correlationId != null) {
            b.header("X-Correlation-Id", correlationId.toString());
        }
        if (call.ifMatch() != null) {
            b.header("If-Match", call.ifMatch());
        }
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new ErpResponse(r.statusCode(), r.body() == null ? "" : r.body());
        } catch (HttpTimeoutException e) {
            throw new ErpUnavailableException(call.operation() + " timed out", true, e);
        } catch (IOException e) {
            throw new ErpUnavailableException(call.operation() + " failed: " + e.getClass().getSimpleName(), false, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ErpUnavailableException(call.operation() + " interrupted", false, e);
        }
    }
}
