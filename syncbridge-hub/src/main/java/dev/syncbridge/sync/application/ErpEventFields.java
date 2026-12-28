package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.ValidationException;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Required-field reads shared by the MSG-10 to MSG-13 transformers (docs/12 §4.3). */
final class ErpEventFields {

    private ErpEventFields() {
    }

    static String required(JsonNode p, String field) {
        String v = JsonFields.text(p, field);
        if (v == null || v.isBlank()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, field, "missing");
        }
        return v;
    }

    static long version(JsonNode p) {
        Long v = JsonFields.longValue(p, "version");
        if (v == null || v < 1) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "version", "missing or not positive");
        }
        return v;
    }

    static Instant occurredAt(JsonNode p, InboundEvent e) {
        Instant at = JsonFields.instant(p, "occurredAt");
        at = at != null ? at : e.sourceTimestamp();
        if (at == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "occurredAt", "missing");
        }
        return at;
    }

    static @Nullable UUID causedBy(JsonNode p) {
        JsonNode c = p.path("causedBy");
        String id = c.isObject() ? JsonFields.text(c, "commandId") : null;
        try {
            return id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException ex) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "causedBy.commandId", "not a UUID");
        }
    }
}
