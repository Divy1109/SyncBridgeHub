package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.ErpClient.ErpCall;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Step 1 of WF-06: parses and validates the envelope and maps it to its ERP call (docs/12 §3.4, §4.3). Anything that
 * does not parse is {@link PoisonCommandException}. Schema version 1 is the only one so far (consumers accept the
 * current and previous version for one release).
 */
public class CommandEnvelopeParser {

    static final int SCHEMA_VERSION = 1;
    private final JsonMapper json;

    public CommandEnvelopeParser(JsonMapper json) {
        this.json = json;
    }

    public ErpCommand parse(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw new PoisonCommandException("Envelope is not JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new PoisonCommandException("Envelope is not a JSON object");
        }
        String typeName = text(root, "type");
        ErpCommandType type = ErpCommandType.fromWire(typeName)
                .orElseThrow(() -> new PoisonCommandException("Unknown command type " + typeName));
        int version = root.path("schemaVersion").asInt(-1);
        if (version != SCHEMA_VERSION) {
            throw new PoisonCommandException("Unsupported schemaVersion " + version + " for " + typeName);
        }
        JsonNode payload = root.path("payload");
        if (!payload.isObject()) {
            throw new PoisonCommandException("Envelope has no payload object");
        }
        return new ErpCommand(uuid(root, "commandId", true), uuid(root, "messageId", true), type, version,
                uuid(root, "correlationId", false), optionalText(root, "causationRef"), uuid(root, "replayOf", false),
                text(root.path("aggregate"), "id"), payload);
    }

    /** The ERP call of a command (docs/12 §3.4). */
    public ErpCall call(ErpCommand c) {
        JsonNode p = c.payload();
        return switch (c.type()) {
            case ENSURE_CUSTOMER -> {
                ObjectNode body = json.createObjectNode();
                body.put("name", text(p, "name"));
                body.set("shippingAddress", object(p, "shippingAddress"));
                yield new ErpCall("ensureCustomer", "PUT", "/customers/by-external-ref/" + segment(text(p, "sfAccountId")),
                        body.toString(), null);
            }
            case CREATE_SALES_ORDER -> {
                for (String f : new String[] {"externalRef", "customerId", "currency"}) {
                    text(p, f);
                }
                object(p, "shippingAddress");
                if (!p.path("lines").isArray() || p.path("lines").isEmpty()) {
                    throw new PoisonCommandException("CreateSalesOrder has no lines");
                }
                yield new ErpCall("createSalesOrder", "POST", "/orders", p.toString(), null);
            }
            case RESERVE_STOCK -> new ErpCall("reserveStock", "POST",
                    "/orders/" + segment(text(p, "erpOrderId")) + "/reservations", "{}", null);
            case CONFIRM_SALES_ORDER -> new ErpCall("confirmSalesOrder", "POST",
                    "/orders/" + segment(text(p, "erpOrderId")) + "/confirmation", "{}", null);
            case RELEASE_RESERVATION -> new ErpCall("releaseReservation", "POST",
                    "/reservations/" + segment(text(p, "reservationId")) + "/release", "{}", null);
            case CANCEL_SALES_ORDER -> {
                ObjectNode body = json.createObjectNode();
                body.put("reason", p.path("reason").isString() ? p.path("reason").asString() : "");
                yield new ErpCall("cancelSalesOrder", "POST",
                        "/orders/" + segment(text(p, "erpOrderId")) + "/cancellation", body.toString(), null);
            }
            case UPSERT_CUSTOMER_ADDRESS -> {
                JsonNode expected = p.path("expectedVersion");
                if (!expected.canConvertToLong()) {
                    throw new PoisonCommandException("UpsertCustomerAddress has no expectedVersion");
                }
                yield new ErpCall("upsertCustomerAddress", "PUT",
                        "/customers/" + segment(text(p, "erpCustomerId")) + "/shipping-address",
                        object(p, "address").toString(), "\"" + expected.asLong() + "\"");
            }
        };
    }

    private static String text(JsonNode node, String field) {
        String v = optionalText(node, field);
        if (v == null || v.isBlank()) {
            throw new PoisonCommandException("Missing field " + field);
        }
        return v;
    }

    private static @Nullable String optionalText(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asString();
    }

    private static JsonNode object(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (!v.isObject()) {
            throw new PoisonCommandException("Missing object " + field);
        }
        return v;
    }

    private static @Nullable UUID uuid(JsonNode node, String field, boolean required) {
        String v = optionalText(node, field);
        if (v == null) {
            if (required) {
                throw new PoisonCommandException("Missing field " + field);
            }
            return null;
        }
        try {
            return UUID.fromString(v);
        } catch (IllegalArgumentException e) {
            throw new PoisonCommandException(field + " is not a UUID", e);
        }
    }

    private static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
