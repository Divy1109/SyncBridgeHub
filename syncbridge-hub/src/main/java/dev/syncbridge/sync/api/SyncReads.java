package dev.syncbridge.sync.api;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.TimelineEntry;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Ops-api reads of sync state (ENT-05, 06, 07): API-01, 05, 06, 21, 22, 24, 33, 36. */
public interface SyncReads {

    /**
     * API-05 filters. {@code correlationId} matches the record's last correlation ID or, through {@code ids}, the
     * Salesforce or ERP IDs of inbox events with that correlation ID.
     */
    record RecordFilter(@Nullable String entity, @Nullable String sfId, @Nullable String erpId,
                        @Nullable UUID correlationId, @Nullable Collection<String> ids, @Nullable String status,
                        @Nullable Boolean hasOpenConflict) {
    }

    /** API-21 filters; {@code status} defaults to OPEN. */
    record ConflictFilter(@Nullable String status, @Nullable String entity, @Nullable String caseType) {
    }

    /** API-05, newest change first; items carry {@code openConflicts}. */
    Page records(RecordFilter filter, PageRequest page);

    /** API-06: the record with {@code groups} (policy, base, Salesforce and ERP sides) and {@code openConflicts}. */
    Optional<Map<String, Object>> record(UUID id);

    /** API-21, oldest first. */
    Page conflicts(ConflictFilter filter, PageRequest page);

    /** API-22. */
    Optional<Map<String, Object>> conflict(UUID id);

    /** API-24. */
    List<Map<String, Object>> fieldPolicies();

    long openConflicts();

    /** Conflict cases of the records or correlation IDs (API-33, API-36). */
    List<TimelineEntry> timeline(Collection<UUID> recordIds, Collection<UUID> correlationIds, int limit);
}
