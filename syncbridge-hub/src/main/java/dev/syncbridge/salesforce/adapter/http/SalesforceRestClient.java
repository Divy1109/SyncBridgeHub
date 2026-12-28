package dev.syncbridge.salesforce.adapter.http;

import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.ApiGovernor;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * REST access to Salesforce (CMP-10). Every call takes governor tokens first (ADR-0011), carries
 * {@code Sforce-Call-Options: client=SyncBridge} (echo evidence, §2.5 of docs/12), reports {@code Sforce-Limit-Info}
 * to the governor, and on {@code 401} drops the token and retries exactly once with a fresh one (FC-18).
 */
public class SalesforceRestClient {

    public static final String CALL_OPTIONS = "Sforce-Call-Options";
    public static final String CALL_OPTIONS_VALUE = "client=SyncBridge";
    public static final String LIMIT_INFO = "Sforce-Limit-Info";

    /** A response body (parsed JSON, null for 204) with its HTTP status. */
    public record Response(int status, @Nullable JsonNode body) {
    }

    /** A text response (Bulk API 2.0 CSV results) with its headers ({@code Sforce-Locator}). */
    public record Text(int status, String body, java.net.http.HttpHeaders headers) {
    }

    private final SalesforceTokenProvider tokens;
    private final ApiGovernor governor;
    private final HttpClient http;
    private final JsonMapper json;
    private final String apiVersion;
    private final Duration readTimeout;

    public SalesforceRestClient(SalesforceTokenProvider tokens, ApiGovernor governor, HttpClient http, JsonMapper json,
                                String apiVersion, Duration readTimeout) {
        this.tokens = tokens;
        this.governor = governor;
        this.http = http;
        this.json = json;
        this.apiVersion = apiVersion;
        this.readTimeout = readTimeout;
    }

    /** {@code GET /services/data/<version><path>}. */
    public Response get(String path, Lane lane) {
        return call("GET", path, null, lane);
    }

    /** A mutating call; {@code body} is serialised as JSON. */
    public Response send(String method, String path, Object body, Lane lane) {
        return call(method, path, json.writeValueAsString(body), lane);
    }

    /** {@code GET} of a text body ({@code Accept: text/csv}); errors are mapped as for JSON calls. */
    public Text getText(String path, Lane lane) {
        HttpResponse<String> r = exchangeWithRetry("GET", path, null, lane, "text/csv");
        toResponseChecked(r);
        return new Text(r.statusCode(), r.body() == null ? "" : r.body(), r.headers());
    }

    /** A usage probe ({@code GET}) that only an unexpired {@code LIMIT_PAUSED} stops (governor-refresh). */
    public Response probe(String path) {
        return call("GET", path, null, null);
    }

    private Response call(String method, String path, @Nullable String body, @Nullable Lane lane) {
        return toResponse(exchangeWithRetry(method, path, body, lane, "application/json"));
    }

    private HttpResponse<String> exchangeWithRetry(String method, String path, @Nullable String body,
                                                   @Nullable Lane lane, String accept) {
        take(lane);
        SalesforceSession session = tokens.session();
        HttpResponse<String> response = exchange(session, method, path, body, accept);
        if (response.statusCode() == 401) {
            tokens.invalidate(session);
            SalesforceSession fresh = tokens.session();
            take(lane);
            response = exchange(fresh, method, path, body, accept);
            if (response.statusCode() == 401) {
                throw new SyncBridgeException(ErrorCode.SF_AUTH,
                        "Salesforce rejected a freshly minted token (" + sfErrorCode(response.body()) + ")");
            }
        }
        return response;
    }

    private void take(@Nullable Lane lane) {
        if (lane == null) {
            governor.acquireProbe();
        } else {
            governor.acquire(lane, 1);
        }
    }

    private HttpResponse<String> exchange(SalesforceSession session, String method, String path, @Nullable String body,
                                          String accept) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(session.instanceUrl() + "/services/data/" + apiVersion + path))
                .timeout(readTimeout)
                .header("Authorization", "Bearer " + session.accessToken())
                .header("Accept", accept)
                .header(CALL_OPTIONS, CALL_OPTIONS_VALUE);
        CorrelationContext.current().ifPresent(id -> b.header(CorrelationContext.HEADER, id.toString()));
        if (body != null) {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            HttpResponse<String> response = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            response.headers().firstValue(LIMIT_INFO).flatMap(ApiUsage::parse).ifPresent(governor::observe);
            return response;
        } catch (HttpTimeoutException e) {
            throw new SyncBridgeException(ErrorCode.SF_TIMEOUT, method + " " + path + " timed out", e);
        } catch (IOException e) {
            throw new SyncBridgeException(ErrorCode.SF_5XX, method + " " + path + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SyncBridgeException(ErrorCode.SF_TIMEOUT, "interrupted during " + method + " " + path, e);
        }
    }

    private Response toResponse(HttpResponse<String> r) {
        toResponseChecked(r);
        return new Response(r.statusCode(), r.body() == null || r.body().isBlank() ? null : json.readTree(r.body()));
    }

    /** Throws the mapped error for a non-2xx response; records success otherwise. */
    private void toResponseChecked(HttpResponse<String> r) {
        int s = r.statusCode();
        if (s >= 200 && s < 300) {
            governor.succeeded();
            return;
        }
        String code = sfErrorCode(r.body());
        String detail = "HTTP " + s + " " + code;
        if (s == 403 && "REQUEST_LIMIT_EXCEEDED".equals(code)) {
            governor.limitExceeded(detail);
            throw new SyncBridgeException(ErrorCode.SF_LIMIT_EXCEEDED, detail);
        }
        if (s == 404) {
            throw new SyncBridgeException(ErrorCode.SF_NOT_FOUND, detail);
        }
        if (s >= 500) {
            throw new SyncBridgeException(ErrorCode.SF_5XX, detail);
        }
        if ("UNABLE_TO_LOCK_ROW".equals(code)) {
            throw new SyncBridgeException(ErrorCode.SF_LOCK, detail);
        }
        throw new SyncBridgeException(ErrorCode.SF_VALIDATION, detail);
    }

    /** First {@code errorCode} of a Salesforce error array ({@code [{"errorCode":…,"message":…}]}). */
    private String sfErrorCode(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode n = json.readTree(body);
            JsonNode first = n.isArray() && !n.isEmpty() ? n.get(0) : n;
            return first.path("errorCode").asString("");
        } catch (RuntimeException e) {
            return "";
        }
    }
}
