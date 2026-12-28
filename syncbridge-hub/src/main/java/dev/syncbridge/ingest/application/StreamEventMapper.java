package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-01 steps 2–3: turns a decoded Pub/Sub event into inbox rows. CDC events naming several records are exploded into
 * one row per record ({@code <eventId>:<recordId>}, docs/12 §2.3); gap events wait for a fetch ({@code NEEDS_FETCH});
 * undecodable or keyless events are stored {@code QUARANTINED} on a key of their own so they block nothing.
 */
@Component
public class StreamEventMapper {

    static final String ORDER_CHANNEL = "/event/SB_Order_Submitted__e";
    private static final Set<String> GAP_FETCH = Set.of("GAP_CREATE", "GAP_UPDATE", "GAP_DELETE", "GAP_UNDELETE",
            "GAP_OVERFLOW"); // the gap fetcher reads the record, or opens a backfill for an overflow (WF-09)
    private static final Set<String> CDC_ENTITIES = Set.of("account", "opportunity");
    private final JsonMapper json;
    private final IdGenerator ids;

    public StreamEventMapper(JsonMapper json, IdGenerator ids) {
        this.json = json;
        this.ids = ids;
    }

    public List<NewInboxEvent> toInboxEvents(StreamEvent e) {
        boolean platformEvent = e.channel().startsWith("/event/");
        InboxSource source = platformEvent ? InboxSource.SF_PLATFORM_EVENT : InboxSource.SF_CDC;
        String channelEntity = platformEvent ? "opportunity" : entityOfChannel(e.channel());
        if (!e.decoded()) {
            return List.of(quarantined(e, source, channelEntity, ErrorCode.DESERIALIZATION_FAILED, e.decodeError()));
        }
        JsonNode payload = json.readTree(e.payloadJson());
        return platformEvent ? orderSubmitted(e, payload) : changeEvent(e, payload, channelEntity);
    }

    private List<NewInboxEvent> orderSubmitted(StreamEvent e, JsonNode p) {
        String opportunityId = text(p, "Opportunity_Id__c");
        if (opportunityId == null) {
            return List.of(quarantined(e, InboxSource.SF_PLATFORM_EVENT, "opportunity", ErrorCode.VALIDATION_FAILED,
                    "Opportunity_Id__c missing"));
        }
        return List.of(new NewInboxEvent(InboxSource.SF_PLATFORM_EVENT, e.eventId(), e.channel(), e.replayId().bytes(),
                "opportunity", opportunityId, "ORDER_SUBMITTED", millis(p.get("CreatedDate")), null,
                text(p, "CreatedById"), null, null, e.schemaId(), e.payloadJson(),
                correlation(text(p, "Correlation_Id__c")), InboxStatus.RECEIVED, null, null));
    }

    private List<NewInboxEvent> changeEvent(StreamEvent e, JsonNode p, String channelEntity) {
        JsonNode h = p.path("ChangeEventHeader");
        String entity = h.path("entityName").asString(channelEntity).toLowerCase(Locale.ROOT);
        if (!CDC_ENTITIES.contains(entity)) {
            return List.of(quarantined(e, InboxSource.SF_CDC, channelEntity, ErrorCode.VALIDATION_FAILED,
                    "unexpected entity " + entity));
        }
        String changeType = h.path("changeType").asString("UPDATE");
        List<String> recordIds = strings(h.get("recordIds"));
        if (recordIds.isEmpty()) {
            recordIds = List.of("*"); // GAP_OVERFLOW names no record: one row for the whole entity
        }
        List<String> changed = strings(h.get("changedFields"));
        Instant commitTs = millis(h.get("commitTimestamp"));
        Instant modified = millis(p.get("LastModifiedDate"));
        InboxStatus status = GAP_FETCH.contains(changeType) ? InboxStatus.NEEDS_FETCH : InboxStatus.RECEIVED;
        UUID correlation = ids.newId();
        List<NewInboxEvent> rows = new ArrayList<>(recordIds.size());
        for (String recordId : recordIds) {
            String eventId = recordIds.size() > 1 ? e.eventId() + ":" + recordId : e.eventId();
            rows.add(new NewInboxEvent(InboxSource.SF_CDC, eventId, e.channel(), e.replayId().bytes(), entity, recordId,
                    changeType, commitTs, modified == null ? null : modified.toString(), text(h, "commitUser"),
                    text(h, "changeOrigin"), changed, e.schemaId(), e.payloadJson(), correlation, status, null, null));
        }
        return rows;
    }

    private NewInboxEvent quarantined(StreamEvent e, InboxSource source, String entity, ErrorCode code,
                                      @Nullable String why) {
        String note = (why == null ? code.name() : why);
        String payload = json.writeValueAsString(java.util.Map.of("undecodable", true, "error", note));
        return new NewInboxEvent(source, e.eventId(), e.channel(), e.replayId().bytes(), entity, "poison:" + e.eventId(),
                "SNAPSHOT", null, null, null, null, null, e.schemaId(), payload, ids.newId(), InboxStatus.QUARANTINED,
                code.name(), note.length() > 500 ? note.substring(0, 500) : note);
    }

    static String entityOfChannel(String channel) {
        if (channel.endsWith("/AccountChangeEvent")) {
            return "account";
        }
        if (channel.endsWith("/OpportunityChangeEvent")) {
            return "opportunity";
        }
        throw new IllegalArgumentException("channel not on the allow-list: " + channel);
    }

    private UUID correlation(@Nullable String value) {
        if (value != null) {
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException ignored) {
                // not a UUID: start a new correlation
            }
        }
        return ids.newId();
    }

    private static @Nullable String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static @Nullable Instant millis(@Nullable JsonNode v) {
        return v == null || v.isNull() || !v.isNumber() ? null : Instant.ofEpochMilli(v.asLong());
    }

    private static List<String> strings(@Nullable JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array != null && array.isArray()) {
            array.forEach(n -> out.add(n.asString()));
        }
        return out;
    }
}
