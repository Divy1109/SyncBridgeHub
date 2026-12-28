package dev.syncbridge.sfwriter.api;

import dev.syncbridge.platform.api.TimelineEntry;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ops-api reads of Salesforce write requests (ENT-08): API-01, 06, 33, 36. */
public interface SfWriteReads {

    /** API-01: {@code sfWritesPending} and {@code sfWritesOldestAgeSeconds}. */
    Map<String, Object> backlog();

    /** API-06 {@code pendingWrites}: PENDING or IN_FLIGHT writes to the record. */
    List<Map<String, Object>> pendingWrites(String recordKey);

    /** Writes to the records or under the correlation IDs (API-33, API-36). */
    List<TimelineEntry> timeline(Collection<String> recordKeys, Collection<UUID> correlationIds, int limit);
}
