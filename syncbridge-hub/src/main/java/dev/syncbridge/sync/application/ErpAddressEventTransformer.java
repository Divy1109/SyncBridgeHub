package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.ErpAddressChange;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.ValidationException;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MSG-11 {@code CustomerAddressChanged} v1 (QUE-03, stored by {@code ErpEventIntake}) to {@link ErpAddressChange}. */
@Component
public class ErpAddressEventTransformer implements Transformer<ErpAddressChange> {

    private final JsonMapper json;

    public ErpAddressEventTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("ERP_EVENT", "customer", 1);
    }

    @Override
    public ErpAddressChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        String customerId = JsonFields.text(p, "customerId");
        if (customerId == null || customerId.isBlank()) {
            customerId = event.entityId();
        }
        JsonNode a = p.path("address");
        if (!a.isObject()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "address", "missing");
        }
        Long version = JsonFields.longValue(p, "version");
        if (version == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "version", "missing");
        }
        CanonicalAddress address = new CanonicalAddress(JsonFields.text(a, "street"), JsonFields.text(a, "city"),
                JsonFields.text(a, "state"), JsonFields.text(a, "postalCode"), JsonFields.text(a, "country"));
        if (!address.countryIsAlpha2()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "address.country", "not ISO alpha-2");
        }
        Instant occurredAt = JsonFields.instant(p, "occurredAt");
        if (occurredAt == null) {
            occurredAt = event.sourceTimestamp();
        }
        if (occurredAt == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "occurredAt", "missing");
        }
        return new ErpAddressChange(customerId, JsonFields.text(p, "externalRef"), address, version, occurredAt,
                causedBy(p.path("causedBy")));
    }

    private static @Nullable UUID causedBy(JsonNode c) {
        String id = c.isObject() ? JsonFields.text(c, "commandId") : null;
        try {
            return id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "causedBy.commandId", "not a UUID");
        }
    }
}
