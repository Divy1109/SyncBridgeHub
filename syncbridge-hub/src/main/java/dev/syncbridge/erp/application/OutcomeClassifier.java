package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.CommandOutcome.Status;
import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.port.ErpClient.ErpResponse;
import dev.syncbridge.erp.port.ErpClient.ErpUnavailableException;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.PiiMaskingPolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Step 3 of WF-06: an ERP answer becomes a {@link CommandOutcome} by the table of docs/12 §3.4 and the error catalogue
 * of docs/13 §3.2. A 2xx, or {@code 409 order-exists} with {@code matches = true}, is success; {@code out-of-stock},
 * {@code invalid-state} and {@code 412} are business answers; other 4xx are permanent; 5xx, 429 and no answer are
 * retryable.
 */
public class OutcomeClassifier {

    private static final int DETAIL_MAX = 500;
    private final JsonMapper json;

    public OutcomeClassifier(JsonMapper json) {
        this.json = json;
    }

    public CommandOutcome classify(ErpCommand c, ErpResponse r, int attempt) {
        JsonNode body = parse(r.body());
        String problem = text(body, "code");
        if (r.status() >= 200 && r.status() < 300) {
            return outcome(c, Status.SUCCEEDED, null, results(body), null, attempt);
        }
        return switch (r.status()) {
            case 409 -> switch (problem == null ? "" : problem) {
                case "order-exists" -> body.path("matches").asBoolean(false)
                        ? outcome(c, Status.SUCCEEDED, null, Map.of("orderId", text(body, "orderId", "")), null,
                                attempt)
                        : outcome(c, Status.FAILED_PERMANENT, ErrorCode.ERP_ORDER_MISMATCH,
                                Map.of("orderId", text(body, "orderId", "")), detail(body, r), attempt);
                case "out-of-stock" -> outcome(c, Status.BUSINESS_REJECTED, ErrorCode.ERP_OUT_OF_STOCK, Map.of(),
                        shortages(body), attempt);
                default -> outcome(c, Status.BUSINESS_REJECTED, ErrorCode.ERP_INVALID_STATE, Map.of(), detail(body, r),
                        attempt);
            };
            case 412 -> outcome(c, Status.BUSINESS_REJECTED, ErrorCode.ERP_VERSION_MISMATCH,
                    results(body.path("current")), detail(body, r), attempt);
            case 404 -> outcome(c, Status.FAILED_PERMANENT, ErrorCode.ERP_NOT_FOUND, Map.of(), detail(body, r), attempt);
            case 429 -> outcome(c, Status.FAILED_RETRYABLE, ErrorCode.ERP_429, Map.of(), detail(body, r), attempt);
            default -> r.status() >= 500
                    ? outcome(c, Status.FAILED_RETRYABLE, ErrorCode.ERP_5XX, Map.of(), detail(body, r), attempt)
                    : outcome(c, Status.FAILED_PERMANENT, ErrorCode.ERP_VALIDATION, Map.of(), detail(body, r), attempt);
        };
    }

    /**
     * No answer: a timeout is {@code ERP_TIMEOUT}; a refused or reset connection counts as the ERP being down (5xx); an
     * open circuit is {@code ERP_CIRCUIT_OPEN}; a full local bulkhead is back-pressure like a 429.
     */
    public CommandOutcome unavailable(ErpCommand c, ErpUnavailableException e, int attempt) {
        ErrorCode code = switch (e.reason()) {
            case TIMEOUT -> ErrorCode.ERP_TIMEOUT;
            case CONNECTION -> ErrorCode.ERP_5XX;
            case CIRCUIT_OPEN -> ErrorCode.ERP_CIRCUIT_OPEN;
            case BULKHEAD_FULL -> ErrorCode.ERP_429;
        };
        return outcome(c, Status.FAILED_RETRYABLE, code, Map.of(), cut(e.getMessage()), attempt);
    }

    private static CommandOutcome outcome(ErpCommand c, Status status, @Nullable ErrorCode code,
                                          Map<String, String> result, @Nullable String detail, int attempt) {
        return new CommandOutcome(c.commandId(), c.type(), status, code, result, detail, c.correlationId(),
                c.causationRef(), c.replayOf(), c.aggregateId(), attempt);
    }

    /** Identifiers the owner needs from a success body: ERP {@code id} by resource, reservation ID and version. */
    private static Map<String, String> results(JsonNode body) {
        Map<String, String> m = new LinkedHashMap<>();
        String id = text(body, "id");
        if (id != null) {
            m.put(id.startsWith("C-") ? "customerId" : "orderId", id);
        }
        putIfPresent(m, "reservationId", text(body, "reservationId"));
        putIfPresent(m, "status", text(body, "status"));
        putIfPresent(m, "externalRef", text(body, "externalRef"));
        m.putAll(versionOf(body));
        m.putAll(addressOf(body));
        return m;
    }

    /**
     * A customer's stored shipping address as {@code shippingAddress.<field>} (ERPAPI-01/02/03 and the 412 body's
     * {@code current}), so the owner can compare it without another ERP read inside its transaction.
     */
    private static Map<String, String> addressOf(JsonNode node) {
        JsonNode a = node.path("shippingAddress");
        if (!a.isObject()) {
            return Map.of();
        }
        Map<String, String> m = new LinkedHashMap<>();
        for (String f : List.of("street", "city", "state", "postalCode", "country")) {
            JsonNode v = a.path(f);
            if (v.isString()) {
                m.put("shippingAddress." + f, v.asString());
            }
        }
        return m;
    }

    private static Map<String, String> versionOf(JsonNode node) {
        JsonNode v = node.path("version");
        return v.canConvertToLong() ? Map.of("version", Long.toString(v.asLong())) : Map.of();
    }

    private static @Nullable String shortages(JsonNode body) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode s : body.path("shortages")) {
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append("Insufficient stock for ").append(s.path("sku").asString()).append(" (requested ")
                    .append(s.path("requested").asInt()).append(", available ").append(s.path("available").asInt())
                    .append(')');
        }
        return sb.isEmpty() ? text(body, "detail") : cut(sb.toString());
    }

    private static String detail(JsonNode body, ErpResponse r) {
        String code = text(body, "code");
        String detail = text(body, "detail");
        return cut("HTTP " + r.status() + (code == null ? "" : " " + code) + (detail == null ? "" : ": " + detail));
    }

    private static @Nullable String cut(@Nullable String s) {
        if (s == null) {
            return null;
        }
        String masked = PiiMaskingPolicy.maskFreeText(s);
        return masked.length() <= DETAIL_MAX ? masked : masked.substring(0, DETAIL_MAX);
    }

    private static void putIfPresent(Map<String, String> m, String key, @Nullable String value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    private static @Nullable String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isValueNode() && !v.isNull() ? v.asString() : null;
    }

    private static String text(JsonNode node, String field, String fallback) {
        String v = text(node, field);
        return v == null ? fallback : v;
    }

    private JsonNode parse(String body) {
        if (body.isBlank()) {
            return json.createObjectNode();
        }
        try {
            JsonNode n = json.readTree(body);
            return n == null ? json.createObjectNode() : n;
        } catch (JacksonException e) {
            return json.createObjectNode();
        }
    }
}
