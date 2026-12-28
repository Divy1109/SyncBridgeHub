package dev.syncbridge.sync.port;

import dev.syncbridge.sync.domain.SyncRecord;
import java.util.Optional;

/** ENT-05 access. {@code findBySfIdForUpdate} takes lock level 4 (docs/13 §2.2). */
public interface SyncRecordRepository {

    /** A record as reconciliation reads it, without a lock: its last change and whether a case is open on it. */
    record Seen(SyncRecord record, java.time.Instant updatedAt, boolean openCase) {
    }

    Optional<Seen> seenBySfId(String entity, String sfId);

    Optional<Seen> seenByErpId(String entity, String erpId);

    Optional<SyncRecord> findBySfIdForUpdate(String entity, String sfId);

    Optional<SyncRecord> findByErpIdForUpdate(String entity, String erpId);

    Optional<SyncRecord> findByIdForUpdate(java.util.UUID id);

    /** Without a lock (dry runs). */
    Optional<SyncRecord> findById(java.util.UUID id);

    /** Inserts a new record; false when another transaction created the same key first. */
    boolean insert(SyncRecord record);

    /** Writes {@code record} with {@code version + 1} if the stored version is still {@code record.version()}. */
    boolean update(SyncRecord record);
}
