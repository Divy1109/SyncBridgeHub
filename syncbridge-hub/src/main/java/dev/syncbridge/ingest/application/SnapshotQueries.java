package dev.syncbridge.ingest.application;

import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * SOQL and snapshot rows of WF-09 (docs/12 §2.3, docs/10 ENT-01). A snapshot is stored as an {@code SF_BACKFILL}
 * inbox row in the shape of a change event body (the same field names the CDC transformers read), event type
 * {@code SNAPSHOT} (or {@code DELETE} when a gap fetch finds the record gone), source timestamp = {@code SystemModstamp},
 * so it joins the record's order and the version checks discard it when a newer change was applied (FR-10).
 */
public final class SnapshotQueries {

    public static final List<String> ENTITIES = List.of("account", "opportunity");
    static final String SCHEMA = "SF_BACKFILL-v1";

    private static final Pattern SF_ID = Pattern.compile("[A-Za-z0-9]{15}([A-Za-z0-9]{3})?");
    private static final DateTimeFormatter REST_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXX");
    private static final Map<String, String> OBJECT = Map.of("account", "Account", "opportunity", "Opportunity");
    private static final Map<String, String> FIELDS = Map.of(
            "account", "Id, Name, ShippingStreet, ShippingCity, ShippingStateCode, ShippingPostalCode, "
                    + "ShippingCountryCode, SystemModstamp, LastModifiedById",
            "opportunity", "Id, StageName, Amount, AccountId, SystemModstamp, LastModifiedById");

    private final JsonMapper json;

    public SnapshotQueries(JsonMapper json) {
        this.json = json;
    }

    /** Records changed in {@code [from, to]}, oldest first; the window is widened to whole seconds. */
    public static String window(String entity, Instant from, Instant to) {
        return "SELECT " + FIELDS.get(known(entity)) + " FROM " + OBJECT.get(entity) + where(from, to)
                + " ORDER BY SystemModstamp, Id";
    }

    public static String count(String entity, Instant from, Instant to) {
        return "SELECT COUNT() FROM " + OBJECT.get(known(entity)) + where(from, to);
    }

    /** One record by ID (gap fetch); the ID is checked, never pasted unchecked into SOQL. */
    public static String byId(String entity, String id) {
        if (!SF_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("not a Salesforce ID: " + id);
        }
        return "SELECT " + FIELDS.get(known(entity)) + " FROM " + OBJECT.get(entity) + " WHERE Id = '" + id + "'";
    }

    private static String where(Instant from, Instant to) {
        Instant start = from.truncatedTo(ChronoUnit.SECONDS);
        Instant end = to.truncatedTo(ChronoUnit.SECONDS).plusSeconds(to.getNano() == 0 ? 0 : 1);
        return " WHERE SystemModstamp >= " + start + " AND SystemModstamp <= " + end;
    }

    private static String known(String entity) {
        if (!OBJECT.containsKey(entity)) {
            throw new IllegalArgumentException("no backfill for entity " + entity);
        }
        return entity;
    }

    /** {@code SystemModstamp} as REST ({@code …000+0000}) or Bulk CSV ({@code …000Z}) gives it. */
    public static Instant timestamp(String s) {
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            return OffsetDateTime.parse(s, REST_TS).toInstant();
        }
    }

    /**
     * The inbox row for one queried record. {@code prefix} makes the event ID: {@code bf:<run>} for a backfill,
     * {@code gap:<inbox id>} for a gap fetch; with the ID and {@code SystemModstamp} it makes re-runs insert nothing.
     */
    public NewInboxEvent row(String prefix, String entity, Map<String, @Nullable String> r, UUID correlationId) {
        String id = Objects.requireNonNull(r.get("Id"), "Id");
        String modstamp = Objects.requireNonNull(r.get("SystemModstamp"), "SystemModstamp");
        Instant ts = timestamp(modstamp);
        return new NewInboxEvent(InboxSource.SF_BACKFILL, prefix + ":" + id + ":" + ts, null, null, entity, id,
                "SNAPSHOT", ts, ts.toString(), r.get("LastModifiedById"), null, List.of(), SCHEMA,
                json.writeValueAsString(payload(entity, r)), correlationId, InboxStatus.RECEIVED, null, null);
    }

    /** A gap fetch that found no record: the record was deleted (or never visible to the integration user). */
    public NewInboxEvent deleted(String prefix, String entity, String id, @Nullable Instant at, UUID correlationId) {
        return new NewInboxEvent(InboxSource.SF_BACKFILL, prefix + ":" + id + ":deleted", null, null, entity, id,
                "DELETE", at, null, null, null, List.of(), SCHEMA, "{}", correlationId, InboxStatus.RECEIVED, null,
                null);
    }

    private static Map<String, @Nullable Object> payload(String entity, Map<String, @Nullable String> r) {
        Map<String, @Nullable Object> p = new LinkedHashMap<>();
        if (entity.equals("account")) {
            p.put("Name", r.get("Name"));
            Map<String, @Nullable Object> a = new LinkedHashMap<>();
            a.put("Street", r.get("ShippingStreet"));
            a.put("City", r.get("ShippingCity"));
            a.put("StateCode", r.get("ShippingStateCode"));
            a.put("PostalCode", r.get("ShippingPostalCode"));
            a.put("CountryCode", r.get("ShippingCountryCode"));
            p.put("ShippingAddress", a);
        } else {
            p.put("StageName", r.get("StageName"));
            String amount = r.get("Amount");
            p.put("Amount", amount == null || amount.isBlank() ? null : new BigDecimal(amount));
            p.put("AccountId", r.get("AccountId"));
        }
        return p;
    }
}
