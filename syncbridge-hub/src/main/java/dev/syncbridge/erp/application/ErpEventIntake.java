package dev.syncbridge.erp.application;

import dev.syncbridge.messaging.api.FailureKind;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.domain.ErrorCode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-07 intake of one QUE-03 message (MSG-10–MSG-13): a valid envelope is stored once in the inbox (TX-01, dedup on
 * {@code (ERP_EVENT, eventId)}); a malformed or unknown one is {@code POISON} and goes to the DLQ at once so its group
 * is not blocked (FC-23). Applying the events to Salesforce is T-5.3.
 */
public class ErpEventIntake {

    /** What the queue adapter does next. */
    public enum Result {
        STORED, DUPLICATE, POISON
    }

    private record Kind(String entity, String eventType) {
    }

    private static final Map<String, Kind> TYPES = Map.of(
            "SalesOrderStatusChanged", new Kind("sales_order", "STATUS_CHANGED"),
            "CustomerAddressChanged", new Kind("customer", "ADDRESS_CHANGED"),
            "ProductUpserted", new Kind("product", "PRODUCT_UPSERTED"),
            "PriceChanged", new Kind("price", "PRICE_CHANGED"));
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(ErpEventIntake.class);

    private final InboxWriter inbox;
    private final MessageFailureRecorder failures;
    private final JsonMapper json;

    public ErpEventIntake(InboxWriter inbox, MessageFailureRecorder failures, JsonMapper json) {
        this.inbox = inbox;
        this.failures = failures;
        this.json = json;
    }

    @Transactional
    public Result accept(String body, int receiveCount, String transportId) {
        NewInboxEvent event;
        try {
            event = parse(body);
        } catch (PoisonCommandException e) {
            try {
                failures.record(FailureKind.ERP_EVENT, "sqs:" + transportId, receiveCount,
                        ErrorCode.DESERIALIZATION_FAILED, e.getMessage(), e.getClass().getName(), null);
            } catch (RuntimeException recordFailure) {
                log.warn("could not record poison ERP event {}: {}", transportId, recordFailure.toString());
            }
            return Result.POISON;
        }
        return inbox.store(List.of(event)).inserted() == 1 ? Result.STORED : Result.DUPLICATE;
    }

    private NewInboxEvent parse(String body) {
        if (body.length() > MAX_BODY_BYTES) {
            throw new PoisonCommandException("ERP event body is larger than 64 KB");
        }
        JsonNode e;
        try {
            e = json.readTree(body);
        } catch (JacksonException ex) {
            throw new PoisonCommandException("ERP event is not JSON: " + ex.getOriginalMessage());
        }
        if (e == null || !e.isObject()) {
            throw new PoisonCommandException("ERP event is not a JSON object");
        }
        UUID eventId = uuid(e, "eventId");
        String type = e.path("type").asString("");
        Kind kind = TYPES.get(type);
        if (kind == null) {
            throw new PoisonCommandException("Unknown ERP event type '" + type + "'");
        }
        if (e.path("schemaVersion").asInt(0) != 1) {
            throw new PoisonCommandException("Unsupported schemaVersion " + e.path("schemaVersion"));
        }
        String aggregateId = e.path("aggregate").path("id").asString("");
        if (aggregateId.isBlank() || !kind.entity().equals(e.path("aggregate").path("type").asString(""))) {
            throw new PoisonCommandException("ERP event aggregate must be " + kind.entity() + " with an id");
        }
        JsonNode payload = e.path("payload");
        if (!payload.isObject()) {
            throw new PoisonCommandException("ERP event payload must be an object");
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(e.path("occurredAt").asString(""));
        } catch (DateTimeParseException ex) {
            throw new PoisonCommandException("ERP event occurredAt is not an instant");
        }
        UUID correlationId = e.hasNonNull("correlationId") ? uuid(e, "correlationId") : eventId;
        JsonNode version = payload.path("version");
        return new NewInboxEvent(InboxSource.ERP_EVENT, eventId.toString(), "QUE-03", null, kind.entity(), aggregateId,
                kind.eventType(), occurredAt, version.canConvertToLong() ? Long.toString(version.asLong()) : null,
                null, null, null, type + "-v1", json.writeValueAsString(payload), correlationId,
                InboxStatus.RECEIVED, null, null);
    }

    private static UUID uuid(JsonNode e, String field) {
        try {
            return UUID.fromString(e.path(field).asString(""));
        } catch (IllegalArgumentException ex) {
            throw new PoisonCommandException("ERP event " + field + " is not a UUID");
        }
    }
}
