package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Shared steps of the ERP-owned changes (MSG-10, MSG-12, MSG-13; FR-10, FR-24): the per-record version check that
 * makes an older or repeated event {@code STALE} (FC-09), recording the ERP side, and saving the record.
 */
final class ErpOwnedChanges {

    private ErpOwnedChanges() {
    }

    /** {@code STALE} when the hub already holds this version or a newer one; null when the event applies. */
    static @Nullable Outcome staleness(SyncRecord r, long version) {
        Long held = r.erpVersion();
        if (held == null || version > held) {
            return null;
        }
        return new Outcome(InboxStatus.STALE, "stale: ERP version " + version + " <= " + held + " already applied");
    }

    static SyncRecord recordErp(SyncRecord r, String group, Map<String, @Nullable String> values, Instant occurredAt,
                                long version) {
        GroupChange c = GroupChange.of(Side.ERP, values, occurredAt, Long.toString(version));
        return r.withGroup(group, r.group(group).withSide(Side.ERP, SideState.of(c))).withErpVersion(version);
    }

    static WriteOrigin origin(SyncRecord r, String group) {
        return new WriteOrigin(WriteOrigin.Kind.SYNC, "sync:" + r.id() + ":" + group, false);
    }

    static void save(SyncRecordRepository records, SyncRecord r, boolean created) {
        if (created ? !records.insert(r) : !records.update(r)) {
            throw new OptimisticConflictException("sync_record " + r.entity() + " " + r.erpId());
        }
    }
}
