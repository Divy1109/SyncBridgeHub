package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.ValidationException;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The validation pipeline of docs/12 §5 (Chain of Responsibility): envelope → schema version → required fields and
 * business rules (in the transformer and the canonical builders). The first failing link classifies the event;
 * every failure here is {@code PERMANENT} and is quarantined after the attempt is recorded.
 */
@Component
public class ValidationChain {

    static final int MAX_PAYLOAD_BYTES = 128 * 1024;
    private static final Set<String> SOURCES = Set.of("SF_CDC", "SF_PLATFORM_EVENT", "SF_BACKFILL", "ERP_EVENT",
            "HUB_COMMAND");
    private final TransformerRegistry registry;
    private final JsonMapper json;

    public ValidationChain(TransformerRegistry registry, JsonMapper json) {
        this.registry = registry;
        this.json = json;
    }

    /** Runs every link and returns the canonical form (a {@code CanonicalOrder}, {@code CustomerChange}, …). */
    public Object transform(InboundEvent event) {
        JsonNode payload = envelope(event);
        Transformer<?> transformer = registry.forKey(new TransformKey(event.source(), event.entity(),
                schemaVersion(event, payload)));
        return transformer.transform(event);
    }

    private JsonNode envelope(InboundEvent e) {
        if (!SOURCES.contains(e.source())) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "source", "unknown source " + e.source());
        }
        if (e.entityId().isBlank()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "entityId", "missing");
        }
        if (e.payloadJson().length() > MAX_PAYLOAD_BYTES) {
            throw ValidationException.of(ErrorCode.PAYLOAD_TOO_LARGE, "payload", "larger than 128 KB");
        }
        try {
            JsonNode n = json.readTree(e.payloadJson());
            if (!n.isObject()) {
                throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "payload", "not a JSON object");
            }
            return n;
        } catch (JacksonException ex) {
            throw ValidationException.of(ErrorCode.DESERIALIZATION_FAILED, "payload", "not JSON");
        }
    }

    /** Platform events carry {@code Schema_Version__c}; CDC and ERP events are version 1 until a v2 exists. */
    private static int schemaVersion(InboundEvent e, JsonNode payload) {
        JsonNode v = payload.get("Schema_Version__c");
        if ("SF_PLATFORM_EVENT".equals(e.source()) && v != null && v.isNumber()) {
            double d = v.asDouble();
            if (d != Math.rint(d)) {
                throw ValidationException.of(ErrorCode.UNKNOWN_SCHEMA_VERSION, "Schema_Version__c", "not whole: " + d);
            }
            return (int) d;
        }
        return 1;
    }
}
