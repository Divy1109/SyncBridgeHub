package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.erp.port.ErpClient;
import dev.syncbridge.erp.port.ErpClient.ErpCall;
import dev.syncbridge.erp.port.ErpClient.ErpResponse;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link ErpExports} over the ERP HTTP client and its resilience stack; reads carry a fresh idempotency key. */
public class HttpErpExports implements ErpExports {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9:_-]{1,64}");

    private final ErpClient erp;
    private final JsonMapper json;

    public HttpErpExports(ErpClient erp, JsonMapper json) {
        this.erp = erp;
        this.json = json;
    }

    @Override
    public Page page(Kind kind, @Nullable Instant modifiedSince, @Nullable String cursor, int limit) {
        StringBuilder path = new StringBuilder(kind.path()).append("?limit=").append(Math.min(200, Math.max(1, limit)));
        if (modifiedSince != null) {
            path.append("&modifiedSince=").append(encode(modifiedSince.toString()));
        }
        if (cursor != null) {
            path.append("&cursor=").append(encode(cursor));
        }
        JsonNode body = call("export " + kind.name().toLowerCase(java.util.Locale.ROOT), path.toString());
        List<Map<String, @Nullable String>> items = new ArrayList<>();
        for (JsonNode item : body.path("items")) {
            items.add(flatten(item));
        }
        String next = body.path("nextCursor").asString(null);
        return new Page(items, next == null || next.isBlank() ? null : next);
    }

    @Override
    public Optional<Map<String, @Nullable String>> one(Kind kind, String id) {
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("not an ERP ID: " + id);
        }
        ErpResponse r = send("read " + kind.name().toLowerCase(java.util.Locale.ROOT), kind.path() + "/" + id);
        if (r.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(flatten(parse(r)));
    }

    private JsonNode call(String operation, String path) {
        return parse(send(operation, path));
    }

    private ErpResponse send(String operation, String path) {
        try {
            return erp.send(new ErpCall(operation, "GET", path, null, null), UUID.randomUUID(), null);
        } catch (ErpClient.ErpUnavailableException e) {
            throw new SyncBridgeException(switch (e.reason()) {
                case TIMEOUT -> ErrorCode.ERP_TIMEOUT;
                case CIRCUIT_OPEN, BULKHEAD_FULL -> ErrorCode.ERP_CIRCUIT_OPEN;
                case CONNECTION -> ErrorCode.ERP_5XX;
            }, e.getMessage(), e);
        }
    }

    private JsonNode parse(ErpResponse r) {
        if (r.status() == 429) {
            throw new SyncBridgeException(ErrorCode.ERP_429, "ERP export throttled");
        }
        if (r.status() >= 500) {
            throw new SyncBridgeException(ErrorCode.ERP_5XX, "ERP export answered " + r.status());
        }
        if (r.status() == 404) {
            throw new SyncBridgeException(ErrorCode.ERP_NOT_FOUND, "ERP export not found");
        }
        if (r.status() < 200 || r.status() >= 300) {
            throw new SyncBridgeException(ErrorCode.ERP_VALIDATION, "ERP export answered " + r.status());
        }
        return json.readTree(r.body());
    }

    /** Nested objects become dotted keys; numbers keep their exact text; arrays are left out. */
    static Map<String, @Nullable String> flatten(JsonNode node) {
        Map<String, @Nullable String> out = new LinkedHashMap<>();
        flatten("", node, out);
        return out;
    }

    private static void flatten(String prefix, JsonNode node, Map<String, @Nullable String> out) {
        for (Map.Entry<String, JsonNode> f : node.properties()) {
            String key = prefix + f.getKey();
            JsonNode v = f.getValue();
            if (v.isObject()) {
                flatten(key + ".", v, out);
            } else if (v.isNull() || v.isMissingNode()) {
                out.put(key, null);
            } else if (v.isNumber()) {
                out.put(key, v.decimalValue().toPlainString());
            } else if (!v.isArray()) {
                out.put(key, v.asString());
            }
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
