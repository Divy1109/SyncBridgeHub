package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-05: the sync map entry of one business record, with an optimistic {@code version} (CR-06). */
public record SyncRecord(UUID id, String entity, @Nullable String sfId, @Nullable String erpId, SyncStatus status,
                         Map<String, GroupState> groups, @Nullable String sfVersion, @Nullable Long erpVersion,
                         long version, @Nullable Instant lastSyncedAt, @Nullable UUID lastCorrelationId) {

    public SyncRecord {
        groups = Map.copyOf(groups);
    }

    public static SyncRecord newFromSalesforce(UUID id, String entity, String sfId) {
        return new SyncRecord(id, entity, sfId, null, SyncStatus.PENDING_LINK, Map.of(), null, null, 0, null, null);
    }

    /** A record the ERP owns (product, price), or one first seen from the ERP; {@code sfId} may be null. */
    public static SyncRecord newFromErp(UUID id, String entity, String erpId, @Nullable String sfId) {
        return new SyncRecord(id, entity, sfId, erpId, SyncStatus.ACTIVE, Map.of(), null, null, 0, null, null);
    }

    public GroupState group(String name) {
        return groups.getOrDefault(name, GroupState.empty());
    }

    public SyncRecord withGroup(String name, GroupState state) {
        Map<String, GroupState> g = new HashMap<>(groups);
        g.put(name, state);
        return new SyncRecord(id, entity, sfId, erpId, status, g, sfVersion, erpVersion, version, lastSyncedAt,
                lastCorrelationId);
    }

    public SyncRecord withStatus(SyncStatus s) {
        return new SyncRecord(id, entity, sfId, erpId, s, groups, sfVersion, erpVersion, version, lastSyncedAt,
                lastCorrelationId);
    }

    /** Linked to the ERP customer {@code erpId}; the ERP version only moves forward. */
    public SyncRecord withErp(String erpId, @Nullable Long erpVersion) {
        Long v = erpVersion == null ? this.erpVersion
                : this.erpVersion == null ? erpVersion : Long.valueOf(Math.max(this.erpVersion, erpVersion));
        return new SyncRecord(id, entity, sfId, erpId, status, groups, sfVersion, v, version, lastSyncedAt,
                lastCorrelationId);
    }

    /** The ERP version only moves forward. */
    public SyncRecord withErpVersion(@Nullable Long v) {
        return erpId == null ? this : withErp(erpId, v);
    }

    /** FC-44: Salesforce accepted a write for this record at {@code at}; the time only moves forward. */
    public SyncRecord withLastSyncedAt(Instant at) {
        Instant t = lastSyncedAt != null && lastSyncedAt.isAfter(at) ? lastSyncedAt : at;
        return new SyncRecord(id, entity, sfId, erpId, status, groups, sfVersion, erpVersion, version, t,
                lastCorrelationId);
    }

    public SyncRecord withSfVersion(@Nullable String v, UUID correlationId) {
        return new SyncRecord(id, entity, sfId, erpId, status, groups, v, erpVersion, version, lastSyncedAt,
                correlationId);
    }
}
