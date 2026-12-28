package dev.syncbridge.platform.api;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Ops-api reads of platform state (ENT-03, ENT-18): API-01, API-33, API-34, API-36. */
public interface PlatformReads {

    /** API-34 filters. */
    record AuditFilter(@Nullable String targetType, @Nullable String targetId, @Nullable String actorId,
                       @Nullable String action, @Nullable String outcome, @Nullable Instant from,
                       @Nullable Instant to) {
    }

    /** API-34, newest first. */
    Page auditEvents(AuditFilter filter, PageRequest page);

    /** Holder of a leader lease that has not expired, or null. */
    @Nullable String leaseHolder(String leaseName);

    /** API-01 {@code erpCircuit}: latest {@code ERP_CIRCUIT_STATE_CHANGED} per instance in the last 7 days. */
    List<Map<String, Object>> erpCircuits();

    /** Audit events of the given targets or correlation IDs, oldest first (API-33, API-36). */
    List<TimelineEntry> auditTimeline(Collection<String> targetIds, Collection<String> correlationIds, int limit);
}
