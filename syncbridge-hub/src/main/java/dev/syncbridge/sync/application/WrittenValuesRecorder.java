package dev.syncbridge.sync.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sfwriter.port.SfWrittenValuesListener;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * TX-07, after a successful Salesforce write: records when the record was last synced (FC-44; Account and Opportunity
 * by Salesforce ID, Product2 and PricebookEntry by their ERP key), and (docs/12 §2.5 step 2) stores the hash of every Account field group the
 * write set completely as the group's Salesforce-side hash, so the CDC event caused by the write is an {@code ECHO}.
 * Hashes are computed exactly as {@link AccountCdcTransformer} and {@link AccountChangeHandler} compute them from CDC.
 */
public class WrittenValuesRecorder implements SfWrittenValuesListener {

    private static final Map<String, String> ENTITY_BY_SOBJECT = Map.of("Account", AccountChangeHandler.ENTITY,
            "Opportunity", ErpOrderStatusHandler.ENTITY, "Product2", ErpProductHandler.ENTITY,
            "PricebookEntry", ErpPriceHandler.ENTITY);

    private final SyncRecordRepository records;
    private final ClockPort clock;

    public WrittenValuesRecorder(SyncRecordRepository records, ClockPort clock) {
        this.records = records;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void onWritten(String sobject, String recordKey, Map<String, @Nullable Object> fields) {
        markSynced(sobject, recordKey);
        if ("PricebookEntry".equals(sobject)) {
            confirmPrice(recordKey);
            return;
        }
        if (!"Account".equals(sobject)) {
            return;
        }
        Map<String, String> hashes = hashes(fields);
        if (hashes.isEmpty()) {
            return;
        }
        SyncRecord r = records.findBySfIdForUpdate(AccountChangeHandler.ENTITY, recordKey).orElse(null);
        if (r == null) {
            return; // nothing synced for this Account yet: its first CDC event is applied normally
        }
        for (Map.Entry<String, String> e : hashes.entrySet()) {
            // closes the matching pending write; when both sides then agree the base moves (ADR-0012)
            // FC-50: remembers when Salesforce accepted it, so an edit it overwrote is recognised when seen
            r = r.withGroup(e.getKey(), r.group(e.getKey()).confirmHubWrite(Side.SALESFORCE, e.getValue(),
                    clock.now()));
        }
        if (!records.update(r)) {
            throw new OptimisticConflictException("sync_record " + r.id() + " changed while storing written hashes");
        }
    }

    /** FC-44: the record's {@code last_synced_at}; a write for a record the hub has no sync record for changes nothing. */
    private void markSynced(String sobject, String recordKey) {
        String entity = ENTITY_BY_SOBJECT.get(sobject);
        if (entity == null) {
            return;
        }
        boolean bySfId = "Account".equals(sobject) || "Opportunity".equals(sobject);
        SyncRecord r = (bySfId ? records.findBySfIdForUpdate(entity, recordKey)
                : records.findByErpIdForUpdate(entity, recordKey)).orElse(null);
        if (r == null) {
            return;
        }
        if (!records.update(r.withLastSyncedAt(clock.now()))) {
            throw new OptimisticConflictException("sync_record " + r.id() + " changed while recording its last sync");
        }
    }

    /** The entry exists in Salesforce now, so later price writes are plain updates of the upserted record. */
    private void confirmPrice(String key) {
        SyncRecord r = records.findByErpIdForUpdate(ErpPriceHandler.ENTITY, key).orElse(null);
        if (r == null || r.group(ErpPriceHandler.GROUP).erp() == null) {
            return;
        }
        var g = r.group(ErpPriceHandler.GROUP);
        if (g.sf() != null && g.sf().hash().equals(java.util.Objects.requireNonNull(g.erp()).hash())) {
            return;
        }
        r = r.withGroup(ErpPriceHandler.GROUP, g.confirm(Side.SALESFORCE, java.util.Objects.requireNonNull(g.erp()).hash()));
        if (!records.update(r)) {
            throw new OptimisticConflictException("sync_record " + r.id() + " changed while confirming a price");
        }
    }

    /** Group → hash for each group whose Salesforce fields are all in the write. */
    static Map<String, String> hashes(Map<String, @Nullable Object> fields) {
        Map<String, String> m = new LinkedHashMap<>();
        if (fields.containsKey("Name")) {
            m.put(CustomerChange.GROUP_NAME, GroupHash.ofName(text(fields.get("Name"))));
        }
        boolean hasState = fields.containsKey("ShippingStateCode") || fields.containsKey("ShippingState");
        boolean hasCountry = fields.containsKey("ShippingCountryCode") || fields.containsKey("ShippingCountry");
        if (fields.containsKey("ShippingStreet") && fields.containsKey("ShippingCity")
                && fields.containsKey("ShippingPostalCode") && hasState && hasCountry) {
            m.put(CustomerChange.GROUP_SHIPPING_ADDRESS, GroupHash.ofAddress(new CanonicalAddress(
                    text(fields.get("ShippingStreet")), text(fields.get("ShippingCity")),
                    first(fields, "ShippingStateCode", "ShippingState"), text(fields.get("ShippingPostalCode")),
                    first(fields, "ShippingCountryCode", "ShippingCountry"))));
        }
        return m;
    }

    private static @Nullable String first(Map<String, @Nullable Object> fields, String preferred, String fallback) {
        String v = text(fields.get(preferred));
        return v != null ? v : text(fields.get(fallback));
    }

    private static @Nullable String text(@Nullable Object v) {
        return v == null ? null : Objects.toString(v);
    }
}
