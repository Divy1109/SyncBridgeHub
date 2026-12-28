package dev.syncbridge.recon.api;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.TimelineEntry;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Ops-api reads of reconciliation (ENT-15, ENT-16): API-01, 27, 28, 29, 36. */
public interface ReconReads {

    /** API-29 filters. */
    record DiffFilter(@Nullable String status, @Nullable String diffType, @Nullable String entity) {
    }

    /** API-27, newest first. */
    Page runs(PageRequest page);

    /** API-28: the run with {@code diffsByType} and {@code diffsByStatus}. */
    Optional<Map<String, Object>> run(UUID id);

    /** API-01 {@code lastReconciliation}, or empty. */
    Optional<Map<String, Object>> lastRun();

    /** When the latest {@code COMPLETED} run finished (ALR-12), or empty if none has. */
    Optional<Instant> lastSuccessAt();

    /** API-29; empty when the run does not exist. */
    Optional<Page> diffs(UUID runId, DiffFilter filter, PageRequest page);

    /** Diffs of the records (Salesforce or ERP ID) for API-36. */
    List<TimelineEntry> timeline(String entity, Collection<String> ids, int limit);
}
