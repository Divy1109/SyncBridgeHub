package dev.syncbridge.salesforce.adapter.http;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.adapter.config.SalesforceProperties;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.TokenMinter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** ADR-0009 §3: posts a signed JWT to {@code <login URL>/services/oauth2/token}. */
public class JwtBearerTokenMinter implements TokenMinter {

    static final String GRANT = "urn:ietf:params:oauth:grant-type:jwt-bearer";
    private final SalesforceProperties props;
    private final HttpClient http;
    private final JsonMapper json;
    private final ClockPort clock;

    public JwtBearerTokenMinter(SalesforceProperties props, HttpClient http, JsonMapper json, ClockPort clock) {
        this.props = props;
        this.http = http;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public SalesforceSession mint() {
        PrivateKey key = privateKey();
        String assertion = JwtAssertion.sign(key, required(props.clientId(), "client-id"),
                required(props.username(), "username"), props.audience(), clock.now());
        HttpRequest request = HttpRequest.newBuilder(URI.create(stripSlash(props.loginUrl()) + "/services/oauth2/token"))
                .timeout(props.readTimeout())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + enc(GRANT) + "&assertion=" + enc(assertion)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new SyncBridgeException(ErrorCode.SF_AUTH, "token endpoint timed out", e);
        } catch (IOException e) {
            throw new SyncBridgeException(ErrorCode.SF_AUTH, "token endpoint unreachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SyncBridgeException(ErrorCode.SF_AUTH, "interrupted while minting a token", e);
        }
        int status = response.statusCode();
        if (status == 200) {
            JsonNode body = json.readTree(response.body());
            String token = body.path("access_token").asString("");
            String instance = body.path("instance_url").asString("");
            if (token.isEmpty() || instance.isEmpty()) {
                throw new SyncBridgeException(ErrorCode.SF_AUTH, "token response lacks access_token or instance_url");
            }
            return new SalesforceSession(token, stripSlash(instance),
                    SalesforceSession.orgIdFromIdentityUrl(body.path("id").asString("")), clock.now());
        }
        String error = errorCode(response.body());
        if (status >= 400 && status < 500) {
            // invalid_grant, invalid_client, unsupported_grant_type: Setup or key problem, retrying will not help
            throw new SyncBridgeException(ErrorCode.SF_AUTH_CONFIG, "token endpoint refused the assertion: " + error);
        }
        throw new SyncBridgeException(ErrorCode.SF_AUTH, "token endpoint returned HTTP " + status + " " + error);
    }

    private PrivateKey privateKey() {
        String pem = props.privateKeyPem();
        if (pem == null || pem.isBlank()) {
            throw new SyncBridgeException(ErrorCode.SF_AUTH_CONFIG, "syncbridge.salesforce.private-key-pem is not set");
        }
        try {
            return JwtAssertion.readPkcs8Pem(pem);
        } catch (GeneralSecurityException e) {
            throw new SyncBridgeException(ErrorCode.SF_AUTH_CONFIG, "private key is not a PKCS#8 RSA PEM", e);
        }
    }

    private String errorCode(String body) {
        try {
            JsonNode n = json.readTree(body);
            return n.path("error").asString("") + " " + n.path("error_description").asString("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String required(@org.jspecify.annotations.Nullable String value, String name) {
        if (value == null || value.isBlank()) {
            throw new SyncBridgeException(ErrorCode.SF_AUTH_CONFIG, "syncbridge.salesforce." + name + " is not set");
        }
        return value;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
